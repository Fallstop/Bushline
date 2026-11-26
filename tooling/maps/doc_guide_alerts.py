"""Alerts for the DOC guide: DOC's current alerts per hut, campsite and walk, refreshed on their own.

  doc_guide_alerts.py refresh [--expect DATASET_JSON ...] [--force] [--max-age-days 7]
  doc_guide_alerts.py verify  --origin URL --release R DIR
  doc_guide_alerts.py restore SAVED_POINTER RELEASE

`refresh` reads the live doc-guide dataset from the store (BUSHLINE_DATA_DIR), fetches only DOC's three
alert lists into <data>/refresh/<stamp>/raw/, rebuilds guide-alerts against the full build the live
release was made from, and compares it with the live alerts, ignoring `fetchedAt`. Its last stdout line is
`changed|stale|forced <dir> <live release> <next release>` (dir holds dataset.json and lock.json) or
`unchanged <live release>`. `verify` checks over HTTP that a release serves that refresh; `restore` puts
back the release pointer saved before a publish whose check failed.
"""
import argparse
import datetime as dt
import fcntl
import gzip
import hashlib
import json
import os
import re
import sys
import time
import urllib.request
from pathlib import Path

import doc_guide_fetch as fetch
import doc_guide_parse as pages

STORE = Path(os.environ.get("BUSHLINE_DATA_DIR") or Path.home() / ".local/share/bushline/tiles")
# Alert list -> the guide kind its assets are.
KINDS = {"huts": "hut", "campsites": "campsite", "tracks": "walk"}
SOURCE_ID = "doc-alerts"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode() + b"\n"


def items(alerts):
    """DOC's alerts for one asset as [{date, heading, blocks}], the detail HTML flattened to text blocks."""
    out = []
    for a in alerts or []:
        item = {"date": pages.clean(a.get("displayDate") or ""), "heading": pages.clean(a.get("heading") or ""),
                "blocks": pages.blocks(pages.tree(a.get("detail") or ""))}
        out.append({k: v for k, v in item.items() if v})
    return out


def asset_index(features):
    """{(alert list, assetId): (feature id, kind, name)} for the guide's huts, campsites and walks. A walk is
    also found by its ID alone, since a track's asset ID without dashes is the walk's page GUID."""
    out = {}
    for f in features:
        p = f["properties"]
        if p["kind"] == "walk":
            out[("tracks", f["id"].removeprefix("doc-walk:"))] = (f["id"], "walk", p.get("name"))
        elif "assetId" in p:
            out[(p["kind"] + "s", p["assetId"])] = (f["id"], p["kind"], p.get("name"))
    return out


def key(kind, asset):
    return (kind, asset.replace("-", "").lower()) if kind == "tracks" and isinstance(asset, str) else (kind, asset)


def alert_features(lists, index):
    """lists: {alert list: (rows, fetchedAt)}. One feature per asset with alerts, sorted by ID, with the time
    its list was fetched. Rows for assets the guide does not hold are counted, not kept."""
    by_id, counts = {}, {kind: {"listed": 0, "joined": 0, "alerts": 0} for kind in lists}
    for kind, (rows, fetched_at) in lists.items():
        for row in rows:
            alerts = items(row.get("alerts"))
            if not alerts:
                continue
            counts[kind]["listed"] += 1
            found = index.get(key(kind, row.get("assetId")))
            if not found:
                continue
            fid, guide_kind, name = found
            counts[kind]["joined"] += 1
            counts[kind]["alerts"] += len(alerts)
            feature = by_id.setdefault(fid, {"type": "Feature", "id": fid, "geometry": None, "properties": {
                "kind": guide_kind, "name": name or pages.clean(row.get("name") or ""), "fetchedAt": fetched_at,
                "alerts": []}})
            feature["properties"]["alerts"] += [a for a in alerts if a not in feature["properties"]["alerts"]]
    return [by_id[k] for k in sorted(by_id)], counts


def content_sha(features):
    """The alerts' hash with every `fetchedAt` left out: equal hashes mean DOC said nothing new."""
    bare = [{**f, "properties": {k: v for k, v in f["properties"].items() if k != "fetchedAt"}} for f in features]
    return sha(canonical(bare))


def alerts_source(fetched_at, lock_name):
    import doc_guide as dg
    return {"id": SOURCE_ID, "title": "DOC API: hut, campsite and track alerts", "url": fetch.API,
            "licensors": [dg.LICENSOR], "producers": [], "licence": dg.CC_BY["id"], "licenceUrl": dg.CC_BY["url"],
            "copyright": "Crown", "acquiredAt": fetched_at, "lock": lock_name}


def read_lists(h):
    return {kind: (json.loads(h.read(f"api/{kind}-alerts")), h.done[f"api/{kind}-alerts"]["fetchedAt"])
            for kind in KINDS if f"api/{kind}-alerts" in h.done}


class Live:
    """The store's current release and its doc-guide dataset, read the way the server reads them."""

    def __init__(self, store):
        self.store = store
        self.pointer_bytes = (store / "current.json").read_bytes()
        self.pointer = json.loads(self.pointer_bytes)
        self.release = self.pointer["release"]
        self.descriptors = {}
        for record in self.pointer.get("datasets", []):
            data = (store / "releases" / self.release / "datasets" / f"{record['id']}.json").read_bytes()
            if sha(data) != record["sha256"]:
                raise SystemExit(f"{self.release}: dataset {record['id']} does not match its pointer record")
            self.descriptors[record["id"]] = json.loads(data)

    def files(self, dataset):
        return {f["id"]: f for f in self.descriptors.get(dataset, {}).get("files", [])}

    def content(self, dataset, file_id):
        f = self.files(dataset).get(file_id)
        if not f:
            return None
        data = gzip.decompress((self.store / "dataset-objects" / f"{f['sha256']}.geojson.gz").read_bytes())
        if sha(data) != f["content"]["sha256"]:
            raise SystemExit(f"{self.release}: {dataset}/{file_id} does not match its descriptor")
        return data


def same_as_live(live, config_path):
    """Problems if a dataset config would publish different files than the live release serves."""
    config = json.loads(Path(config_path).read_text())
    served = live.files(config["id"])
    if not served:
        return [f"{config['id']}: not in live release {live.release}"]
    wanted = {f["id"]: sha(Path(f["path"]).read_bytes()) for f in config["files"]}
    return [f"{config['id']}/{fid}: {config_path} differs from {live.release}"
            for fid in sorted(set(wanted) | set(served))
            if fid not in served or served[fid]["content"]["sha256"] != wanted.get(fid)]


def next_release(live, now):
    """`2026.11-nz16` -> `2026.12-nz17` in December: the month is today's in NZ, the counter goes up by one."""
    m = re.fullmatch(r"(.*?)(\d+)", live.release)
    if not m:
        raise SystemExit(f"cannot number a release after {live.release}")
    prefix, n = m[1], int(m[2])
    prefix = re.sub(r"^\d{4}\.\d{2}", now.astimezone(fetch.NZ).strftime("%Y.%m"), prefix)
    while (live.store / "releases" / f"{prefix}{n + 1}").exists():
        n += 1
    return f"{prefix}{n + 1}"


def refresh(args, harvest=None, now=None):
    now = now or dt.datetime.now(dt.timezone.utc)
    live = Live(args.store)
    guide = live.descriptors.get("doc-guide")
    if not guide:
        raise SystemExit(f"{live.release} has no doc-guide dataset to refresh")
    base = fetch.DATA / "out" / guide["snapshotDate"]
    config = json.loads((base / "dataset.json").read_text())
    problems = same_as_live(live, base / "dataset.json")
    problems = [p for p in problems if not p.startswith("doc-guide/alerts:")]
    for path in args.expect:
        problems += same_as_live(live, path)
    if problems:
        raise SystemExit("the live release is not what this refresh would republish:\n  " + "\n  ".join(problems))
    stamp = now.strftime("%Y%m%dT%H%M%SZ")
    out = fetch.DATA / "refresh" / stamp
    h = harvest
    if h is None:
        h = fetch.Harvest(out / "raw")
        fetch.fetch_alerts(h, fetch.api_key())
    features = []
    for f in config["files"]:
        if f["id"] != "alerts":
            features += json.loads(Path(f["path"]).read_bytes())["features"]
    found, counts = alert_features(read_lists(h), asset_index(features))
    new_sha = content_sha(found)
    old = live.content("doc-guide", "alerts")
    old_sha = content_sha(json.loads(old)["features"]) if old else None
    acquired = next((s.get("acquiredAt") for s in guide["sources"] if s.get("id") == SOURCE_ID), None)
    stale = not acquired or now - dt.datetime.fromisoformat(acquired.replace("Z", "+00:00")) > \
        dt.timedelta(days=args.max_age_days)
    outcome = "forced" if args.force else "changed" if new_sha != old_sha else "stale" if stale else "unchanged"
    data = canonical({"type": "FeatureCollection", "features": found})
    fetched = max(t for _, t in read_lists(h).values())
    lock = {"name": f"doc-guide-alerts-{stamp}", "base": guide["snapshotDate"], "liveRelease": live.release,
            "outcome": outcome, "fetchedAt": {k: t for k, (_, t) in read_lists(h).items()},
            "harvest": {"manifestSha256": sha(h.manifest.read_bytes())},
            "alerts": {"file": "guide-alerts.geojson", "bytes": len(data), "sha256": sha(data),
                       "features": len(found), "contentSha256": new_sha, "liveContentSha256": old_sha, **counts}}
    out.mkdir(parents=True, exist_ok=True)
    if outcome != "unchanged":
        (out / "guide-alerts.geojson").write_bytes(data)
        config["files"] = [{**f, "path": str(out / "guide-alerts.geojson")} if f["id"] == "alerts" else f
                           for f in config["files"]]
        config["sources"] = [s for s in config["sources"] if s.get("id") != SOURCE_ID] + \
            [alerts_source(fetched, lock["name"])]
        (out / "dataset.json").write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n")
    (out / "lock.json").write_text(json.dumps(lock, ensure_ascii=False, indent=1) + "\n")
    (fetch.DATA / "refresh" / "last-check.json").write_text(json.dumps(
        {"checkedAt": now.strftime("%Y-%m-%dT%H:%M:%SZ"), "outcome": outcome, "dir": str(out),
         "liveRelease": live.release}, indent=1) + "\n")
    if outcome == "unchanged":
        return f"unchanged {live.release}"
    return f"{outcome} {out} {live.release} {next_release(live, now)}"


def get(url, timeout=30):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "bushline-refresh"}),
                                timeout=timeout) as r:
        return r.read()


def verify(origin, release, out, wait_s=90, fetch_url=get, sleep=time.sleep):
    """Checks over HTTP that `release` is current and serves this refresh's doc-guide descriptor and alerts."""
    config = json.loads((out / "dataset.json").read_text())
    want = {f["id"]: sha(Path(f["path"]).read_bytes()) for f in config["files"]}
    deadline = time.monotonic() + wait_s
    while True:
        try:
            if json.loads(fetch_url(f"{origin}/v1/release"))["release"] == release:
                break
            problem = "another release"
        except OSError as e:  # a server that is restarting answers again shortly
            problem = str(e)
        if time.monotonic() > deadline:
            raise SystemExit(f"{origin} does not serve {release} as current ({problem})")
        sleep(3)
    pointer = json.loads(fetch_url(f"{origin}/v1/release"))
    record = next(d for d in pointer.get("datasets", []) if d["id"] == "doc-guide")
    data = fetch_url(origin + record["url"])
    if sha(data) != record["sha256"]:
        raise SystemExit(f"{record['url']}: served bytes do not match the release record")
    files = {f["id"]: f for f in json.loads(data)["files"]}
    if {k: f["content"]["sha256"] for k, f in files.items()} != want:
        raise SystemExit(f"{release}: doc-guide files are not this refresh's")
    alerts = files["alerts"]
    packed = fetch_url(origin + alerts["url"])
    if sha(packed) != alerts["sha256"] or sha(gzip.decompress(packed)) != want["alerts"]:
        raise SystemExit(f"{alerts['url']}: served alerts do not match")
    (out / "published.json").write_text(json.dumps({"release": release, "verifiedAt": fetch.utc()}) + "\n")
    return f"{release} serves doc-guide {record['sha256'][:12]} with alerts {alerts['sha256'][:12]}"


def restore(store, saved, release):
    """Puts the saved pointer back, under the store's writer lock, only while `release` is still current."""
    with (store / ".writer.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if json.loads((store / "current.json").read_bytes())["release"] != release:
            raise SystemExit(f"current release is no longer {release}; leaving it alone")
        tmp = store / f".current.{os.getpid()}.tmp"
        tmp.write_bytes(Path(saved).read_bytes())
        with tmp.open("rb") as f:
            os.fsync(f.fileno())
        tmp.replace(store / "current.json")
    return f"restored {json.loads(Path(saved).read_bytes())['release']} as current"


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="command", required=True)
    r = sub.add_parser("refresh")
    r.add_argument("--expect", action="append", default=[], help="another dataset config the publish passes")
    r.add_argument("--force", action="store_true", help="publish even if nothing changed")
    r.add_argument("--max-age-days", type=float, default=7, help="republish unchanged alerts older than this")
    v = sub.add_parser("verify")
    v.add_argument("--origin", required=True)
    v.add_argument("--release", required=True)
    v.add_argument("dir", type=Path)
    s = sub.add_parser("restore")
    s.add_argument("saved", type=Path)
    s.add_argument("release")
    args = ap.parse_args(argv)
    if args.command == "refresh":
        args.store = STORE
        print(refresh(args))
    elif args.command == "verify":
        print(verify(args.origin.rstrip("/"), args.release, args.dir))
    else:
        print(restore(STORE, args.saved, args.release))


if __name__ == "__main__":
    sys.exit(main())
