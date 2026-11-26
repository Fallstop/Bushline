import datetime as dt
import fcntl
import gzip
import hashlib
import http.server
import json
import os
import signal
import subprocess
import threading
import time
from pathlib import Path
import unittest

import doc_guide as dg
import doc_guide_alerts as alerts
import doc_guide_fetch as fetch
from test_doc_guide import Fixture

SCRIPT = Path(__file__).resolve().parent / "doc-guide-refresh.sh"
NOW = dt.datetime(2026, 11, 27, 16, 5, tzinfo=dt.timezone.utc)


def publish(store, release, config_path):
    """The parts of `assemble` a refresh reads: the pointer, the doc-guide descriptor and its gzip objects."""
    config, files = json.loads(Path(config_path).read_text()), []
    for f in config["files"]:
        content = Path(f["path"]).read_bytes()
        packed = gzip.compress(content, mtime=0)
        digest = hashlib.sha256(packed).hexdigest()
        (store / "dataset-objects").mkdir(parents=True, exist_ok=True)
        (store / "dataset-objects" / f"{digest}.geojson.gz").write_bytes(packed)
        files.append({"id": f["id"], "url": f"/v1/o/{digest}.geojson.gz", "sha256": digest,
                      "content": {"sha256": hashlib.sha256(content).hexdigest()}})
    data = json.dumps({**{k: config[k] for k in ("id", "snapshotDate", "sources")}, "files": files}).encode()
    (store / "releases" / release / "datasets").mkdir(parents=True, exist_ok=True)
    (store / "releases" / release / "datasets" / "doc-guide.json").write_bytes(data)
    (store / "current.json").write_text(json.dumps({"release": release, "datasets": [{
        "id": "doc-guide", "url": f"/v1/r/{release}/datasets/doc-guide.json", "sha256": hashlib.sha256(data).hexdigest()}]}))


class RefreshTests(Fixture, unittest.TestCase):
    def setUp(self):
        super().setUp()
        root = Path(self.tmp.name)
        saved_locks, dg.LOCKS = dg.LOCKS, root / "locks"
        self.addCleanup(setattr, dg, "LOCKS", saved_locks)
        dg.LOCKS.mkdir()
        (root / "doc.json").write_text(json.dumps(self.doc_lock))
        dg.main(["build", "--date", "2026-11-24", "--doc-lock", str(root / "doc.json"), "--no-photos"])
        self.store = root / "store"
        publish(self.store, "2026.11-nz16", dg.DATA / "out/2026-11-24/dataset.json")
        self.live = self.store / alerts.LIVE
        self.runs = 0

    def refresh(self, minutes, force=False):
        self.runs += 1
        h = fetch.Harvest(Path(self.tmp.name) / f"raw-{self.runs}", self.site, lambda s: None, lambda *_: None)
        fetch.fetch_alerts(h, "key")
        return alerts.refresh(self.store, force, h, NOW + dt.timedelta(minutes=minutes)).split(":")[0]

    def test_changed_unchanged_and_refused(self):
        self.assertEqual(self.refresh(0), "changed", "the first live file")
        first = json.loads(self.live.read_bytes())
        self.assertEqual({k: first[k] for k in ("schemaVersion", "dataset", "checkedAt", "base")},
                         {"schemaVersion": 1, "dataset": "doc-guide", "checkedAt": "2026-11-27T16:05:00Z",
                          "base": "2026-11-24"})
        self.assertEqual(sorted(first["fetchedAt"]), ["campsites", "huts", "tracks"])
        self.assertEqual([f["id"] for f in first["features"]], ["doc-walk:" + "b" * 32, "doc:HUT-A"])
        self.assertEqual(oct(self.live.stat().st_mode & 0o777), "0o644", "the server runs as another user")

        self.assertEqual(self.refresh(60), "unchanged")
        second = json.loads(self.live.read_bytes())
        self.assertEqual(second.pop("checkedAt"), "2026-11-27T17:05:00Z")
        self.assertEqual(second, {k: v for k, v in first.items() if k != "checkedAt"}, "only checkedAt moves")

        tracks = self.site.bodies[fetch.ALERT_LISTS["tracks"]]
        saved = list(tracks)
        tracks.clear()
        before = self.live.read_bytes()
        saved_floor, alerts.FLOOR = alerts.FLOOR, 1  # the fixture's one walk stands for a kind of many
        try:
            with self.assertRaisesRegex(SystemExit, r"0 walks with alerts, down from 1 \(DOC's list"):
                self.refresh(120)
            self.assertEqual(self.live.read_bytes(), before, "a refused refresh leaves the file alone")
            self.assertEqual(self.refresh(180, force=True), "forced")
        finally:
            alerts.FLOOR = saved_floor
        self.assertEqual([f["id"] for f in json.loads(self.live.read_bytes())["features"]], ["doc:HUT-A"])
        tracks[:] = saved
        self.assertEqual(self.refresh(200), "changed")
        tracks.clear()
        self.assertEqual(self.refresh(220), "changed", "under FLOOR alerts a kind may empty: DOC lifted them")

        tracks[:] = saved + [{"assetId": None, "alerts": []}]
        with self.assertRaisesRegex(SystemExit, "row 2 is not"):
            self.refresh(240)
        tracks[:] = saved
        tracks[0]["alerts"][0]["heading"] = "Slip cleared"
        self.assertEqual(self.refresh(300), "changed")
        self.assertEqual(json.loads(self.live.read_bytes())["features"][0]["properties"]["alerts"][0]["heading"],
                         "Slip cleared")
        lock = json.loads((dg.DATA / "refresh/20261127T210500Z/lock.json").read_text())
        self.assertEqual((lock["outcome"], lock["live"]["features"], lock["live"]["previousFeatures"]),
                         ("changed", 2, 1))

    def test_drops_per_kind_and_in_all(self):
        feats = lambda **n: [{"properties": {"kind": k}} for k, c in n.items() for _ in range(c)]
        self.assertEqual(alerts.drops(feats(hut=200, walk=20), feats(hut=200, walk=5)),
                         ["5 walks with alerts, down from 20"], "one kind's partial outage")
        self.assertEqual(alerts.drops(feats(hut=200, campsite=3), feats(hut=200)), [], "a small kind may empty")
        self.assertEqual(alerts.drops(feats(hut=9, campsite=9), feats(hut=3, campsite=3)),
                         ["6 features with alerts in all, down from 18"], "only the total trips")
        self.assertEqual(alerts.drops(feats(walk=30), feats())[0],
                         "0 walks with alerts, down from 30 (DOC's list had none we could join)")
        self.assertEqual(alerts.drops(feats(hut=100), feats(hut=60)), [], "60% is kept")

    def test_links_items_and_origin(self):
        self.assertEqual(alerts.items([{"heading": " ", "detail": "<p> </p>"}, {"heading": "Slip"}]),
                         [{"heading": "Slip"}], "an alert with nothing to say is skipped")
        for origin in ("https://api.example.org", "http://127.0.0.1:8080", "http://localhost:1"):
            self.assertEqual(fetch.api_origin(origin + "/"), origin)
        for origin in ("http://api.doc.govt.nz", "ftp://127.0.0.1"):
            with self.assertRaises(SystemExit):
                fetch.api_origin(origin)

    def test_live_release_must_be_the_build_on_disk(self):
        walks = dg.DATA / "out/2026-11-24/guide-walks.geojson"
        walks.write_bytes(walks.read_bytes().replace(b"Walk B", b"Walk X"))
        with self.assertRaisesRegex(SystemExit, "is not the doc-guide/walks"):
            self.refresh(0)
        self.assertFalse(self.live.exists())

    def test_old_runs_are_pruned(self):
        old = dg.DATA / "refresh/20260901T000000Z"
        old.mkdir(parents=True)
        self.refresh(0)
        self.assertFalse(old.exists())


class Stub(http.server.BaseHTTPRequestHandler):
    """DOC's three alert lists, from the test's dict; `delay` stalls every answer."""
    lists, delay = {}, 0

    def do_GET(self):
        time.sleep(self.delay)
        body = self.lists.get(self.path)
        self.send_response(200 if body is not None else 404)
        self.end_headers()
        self.wfile.write(json.dumps(body).encode() if body is not None else b"")

    def log_message(self, *args):
        pass


class ScriptTests(RefreshTests):
    """The shell script itself, against a stub DOC on loopback."""

    def setUp(self):
        super().setUp()
        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Stub)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        origin = f"http://127.0.0.1:{server.server_address[1]}"
        Stub.lists = {u.removeprefix(fetch.API_ORIGIN): self.site.bodies[u] for u in fetch.ALERT_LISTS.values()}
        Stub.delay = 0
        self.env = {k: v for k, v in os.environ.items() if k not in ("BUSHLINE_UNIT", "DOC_API_KEY_FILE")} | {
            "BUSHLINE_DOC_API_ORIGIN": origin, "DOC_API_KEY": "test-key", "BUSHLINE_DATA_DIR": str(self.store),
            "BUSHLINE_DOC_GUIDE_DIR": str(dg.DATA)}

    def run_script(self, **env):
        return subprocess.run(["bash", str(SCRIPT)], env=self.env | env, capture_output=True, text=True, timeout=120)

    def test_changed_unchanged_and_refused(self):
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("changed: 2 features", r.stderr)
        first = json.loads(self.live.read_bytes())
        time.sleep(1.1)  # a new run directory and checkedAt
        inode = self.live.stat().st_ino
        r = self.run_script()
        self.assertIn("unchanged", r.stderr)
        second = json.loads(self.live.read_bytes())
        self.assertNotEqual(self.live.stat().st_ino, inode, "replaced by rename, not rewritten in place")
        self.assertEqual({k: v for k, v in second.items() if k != "checkedAt"},
                         {k: v for k, v in first.items() if k != "checkedAt"})
        self.assertEqual([p.name for p in self.live.parent.iterdir()], ["doc-alerts.json"], "no temp files left")

        Stub.lists["/v1/tracks/alerts"] = {"tracks": []}
        before = self.live.read_bytes()
        time.sleep(1.1)
        r = self.run_script()
        self.assertEqual(r.returncode, 1)
        self.assertIn("tracks alerts: expected a list", r.stderr)
        self.assertIn("the live alerts were not changed", r.stderr)
        self.assertEqual(self.live.read_bytes(), before)

        with open(dg.DATA / "refresh/.lock", "w") as held:
            fcntl.flock(held, fcntl.LOCK_EX)
            r = self.run_script()
        self.assertEqual(r.returncode, 1)
        self.assertIn("another refresh is running", r.stderr)
        self.assertIn("the live alerts were not changed", r.stderr, "the other run's marker is not ours")

        Stub.lists["/v1/tracks/alerts"] = self.site.bodies[fetch.ALERT_LISTS["tracks"]]
        (dg.DATA / "refresh/last-check.json").unlink()
        (dg.DATA / "refresh/last-check.json").mkdir()  # fails the bookkeeping after the rename
        time.sleep(1.1)
        r = self.run_script()
        self.assertEqual(r.returncode, 1)
        self.assertIn("after replacing the live alerts", r.stderr)
        (dg.DATA / "refresh/last-check.json").rmdir()

        r = self.run_script(BUSHLINE_UNIT="1")
        self.assertEqual(r.returncode, 1)
        self.assertIn("use LoadCredential", r.stderr)

    def test_stopping_leaves_the_file(self):
        self.assertEqual(self.run_script().returncode, 0)
        before = self.live.read_bytes()
        Stub.delay = 30
        time.sleep(1.1)
        p = subprocess.Popen(["bash", str(SCRIPT)], env=self.env, stderr=subprocess.PIPE, text=True,
                             start_new_session=True)
        time.sleep(3)
        os.killpg(p.pid, signal.SIGTERM)  # what systemd does to the unit's whole cgroup
        _, err = p.communicate(timeout=30)
        self.assertEqual(p.returncode, 143, err)
        self.assertIn("failed (143)", err)
        self.assertEqual(self.live.read_bytes(), before)

    test_live_release_must_be_the_build_on_disk = test_old_runs_are_pruned = None
    test_drops_per_kind_and_in_all = test_links_items_and_origin = None


if __name__ == "__main__":
    unittest.main()
