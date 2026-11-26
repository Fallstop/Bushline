"""Alerts for the DOC guide: DOC's current alerts per hut, campsite and walk.

  doc_guide_alerts.py refresh [--force]

The release build (doc_guide.py) writes them as the `alerts` file of a `doc-guide` release. `refresh`
keeps them current between releases without minting one: it fetches only DOC's three alert lists into
<data>/refresh/<stamp>/raw/, joins them to the doc-guide build the store's current release was made from,
and replaces <store>/live/doc-alerts.json (served at /v1/live/doc-alerts.json) by an atomic rename. A run
that finds nothing new rewrites only `checkedAt`. It refuses lists that are malformed, or that empty a kind
or lose more than 40% of the joined features, unless given --force; then the file is left as it was.
"""
import argparse
import datetime as dt
import gzip
import hashlib
import json
import os
import re
import shutil
import sys
import urllib.parse
from pathlib import Path

import doc_guide_fetch as fetch
import doc_guide_parse as pages

STORE = Path(os.environ.get("BUSHLINE_DATA_DIR") or Path.home() / ".local/share/bushline/tiles")
LIVE = "live/doc-alerts.json"
# Alert list -> the guide kind its assets are.
KINDS = {"huts": "hut", "campsites": "campsite", "tracks": "walk"}
SOURCE_ID = "doc-alerts"
# A refresh that would keep fewer than this share of the joined features needs --force.
KEEP = 0.6
# ...checked only for a kind (or the total) that had at least this many: a few alerts may all lift at once.
FLOOR = 10
# DOC's own pages, other government agencies (NZTA, MPI, councils) and the ArcGIS maps DOC links to.
LINK_HOSTS = re.compile(r"(^|\.)(govt\.nz|arcgis\.com)$")
WROTE = ".wrote"  # under <data>/refresh: written right after the live file is replaced, for the script's log
KEEP_RUNS_DAYS = 45


def sha(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode() + b"\n"


def links(markup):
    """The links in an alert's HTML to government sites or ArcGIS, as https [{text, url}], once each. DOC's
    relative links are made absolute and its older http links upgraded; links within the page are dropped."""
    out = []
    for a in pages.tree(markup or "").find_all("a"):
        href = (a.attrs.get("href") or "").strip()
        if not href or href.startswith("#"):
            continue
        parts = urllib.parse.urlsplit(urllib.parse.urljoin("https://www.doc.govt.nz/", href))
        if parts.scheme not in ("http", "https") or not LINK_HOSTS.search(parts.hostname or ""):
            continue
        url = urllib.parse.urlunsplit(("https", *parts[1:]))
        text = pages.clean(pages.text_of(a))
        if text and all(x["url"] != url for x in out):
            out.append({"text": text, "url": url})
    return out


def items(alerts):
    """DOC's alerts for one asset as [{date, heading, blocks, links}], the detail HTML flattened to blocks."""
    out = []
    for a in alerts or []:
        item = {"date": pages.clean(a.get("displayDate") or ""), "heading": pages.clean(a.get("heading") or ""),
                "blocks": pages.blocks(pages.tree(a.get("detail") or "")), "links": links(a.get("detail"))}
        if item["heading"] or item["blocks"]:
            out.append({k: v for k, v in item.items() if v})
    return out


def asset_index(features):
    """{(alert list, assetId): (feature id, kind, name)} for the guide's huts, campsites and walks. A walk is
    found by its ID alone, since a track's asset ID without dashes is the walk's page GUID."""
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


def validated(kind, rows):
    """DOC's list for a kind, or SystemExit naming what is wrong with it."""
    asset_ok = (lambda a: isinstance(a, str) and fetch.GUID.match(a.lower())) if kind == "tracks" else \
        (lambda a: type(a) is int)
    if not isinstance(rows, list):
        raise SystemExit(f"{kind} alerts: expected a list, got {type(rows).__name__}")
    for n, row in enumerate(rows):
        if not isinstance(row, dict) or not asset_ok(row.get("assetId")) or \
                not isinstance(row.get("alerts"), list) or not all(isinstance(a, dict) for a in row["alerts"]):
            raise SystemExit(f"{kind} alerts: row {n} is not {{assetId, alerts: [...]}}: {json.dumps(row)[:200]}")
    return rows


def alert_features(lists, index):
    """lists: {alert list: rows}. One feature per asset with alerts, sorted by ID. Rows for assets the guide
    does not hold are counted, not kept."""
    by_id, counts = {}, {kind: {"listed": 0, "joined": 0, "alerts": 0} for kind in lists}
    for kind, rows in lists.items():
        for row in validated(kind, rows):
            alerts = items(row["alerts"])
            if not alerts:
                continue
            counts[kind]["listed"] += 1
            found = index.get(key(kind, row["assetId"]))
            if not found:
                continue
            fid, guide_kind, name = found
            counts[kind]["joined"] += 1
            counts[kind]["alerts"] += len(alerts)
            feature = by_id.setdefault(fid, {"type": "Feature", "id": fid, "geometry": None, "properties": {
                "kind": guide_kind, "name": name or pages.clean(row.get("name") or ""), "alerts": []}})
            feature["properties"]["alerts"] += [a for a in alerts if a not in feature["properties"]["alerts"]]
    return [by_id[k] for k in sorted(by_id)], counts


def attribution():
    import doc_guide as dg
    return (f"DOC alerts: © Crown copyright, {dg.LICENSOR}, licensed for reuse under CC BY 4.0 ({dg.CC_BY['url']}). "
            "Taken from DOC's API and reformatted by Bushline; check doc.govt.nz before you go.")


def alerts_source(fetched_at, lock_name):
    import doc_guide as dg
    return {"id": SOURCE_ID, "title": "DOC API: hut, campsite and track alerts", "url": fetch.API,
            "urls": list(fetch.ALERT_LISTS.values()), "licensors": [dg.LICENSOR], "producers": [],
            "licence": dg.CC_BY["id"], "licenceUrl": dg.CC_BY["url"], "copyright": "Crown",
            "acquiredAt": fetched_at, "lock": lock_name}


def read_lists(h):
    return {kind: json.loads(h.read(f"api/{kind}-alerts")) for kind in KINDS if f"api/{kind}-alerts" in h.done}


def fetched_at(h):
    return {kind: h.done[f"api/{kind}-alerts"]["fetchedAt"] for kind in KINDS if f"api/{kind}-alerts" in h.done}


class Live:
    """The store's current release and its doc-guide descriptor, read the way the server reads them."""

    def __init__(self, store):
        self.store = store
        pointer = json.loads((store / "current.json").read_bytes())
        self.release = pointer["release"]
        record = next((d for d in pointer.get("datasets", []) if d["id"] == "doc-guide"), None)
        if not record:
            raise SystemExit(f"{self.release} has no doc-guide dataset to join alerts to")
        data = (store / "releases" / self.release / "datasets" / "doc-guide.json").read_bytes()
        if sha(data) != record["sha256"]:
            raise SystemExit(f"{self.release}: the doc-guide descriptor does not match its pointer record")
        self.guide = json.loads(data)
        self.files = {f["id"]: f for f in self.guide["files"]}

    def content(self, file_id):
        f = self.files[file_id]
        data = gzip.decompress((self.store / "dataset-objects" / f"{f['sha256']}.geojson.gz").read_bytes())
        if sha(data) != f["content"]["sha256"]:
            raise SystemExit(f"{self.release}: doc-guide/{file_id} does not match its descriptor")
        return data


def base_features(live):
    """The release's huts, campsites and walks, from the full build on disk that made them."""
    config = json.loads((fetch.DATA / "out" / live.guide["snapshotDate"] / "dataset.json").read_text())
    features = []
    for f in config["files"]:
        if f["id"] == "alerts":
            continue
        data = Path(f["path"]).read_bytes()
        if f["id"] not in live.files or sha(data) != live.files[f["id"]]["content"]["sha256"]:
            raise SystemExit(f"{f['path']} is not the doc-guide/{f['id']} that {live.release} serves")
        features += json.loads(data)["features"]
    return features


def previous(store, live):
    """The features clients hold now: the live file's, else the release's alerts. And the live body, if any."""
    try:
        body = json.loads((store / LIVE).read_bytes())
        if body.get("schemaVersion") == 1 and body.get("dataset") == "doc-guide":
            return body["features"], body
    except FileNotFoundError:
        pass
    except ValueError:
        pass  # an unreadable live file is replaced, measured against the release
    return json.loads(live.content("alerts"))["features"], None


def drops(before, after):
    """Why a refresh looks like DOC answered wrongly rather than that the alerts changed: a kind, or all of
    them, keeping fewer than KEEP of the features with alerts clients hold. An emptied list is the extreme."""
    count = lambda features: {k: sum(1 for f in features if f["properties"]["kind"] == k) for k in KINDS.values()}
    had, has = count(before), count(after)
    problems = [f"{has[k]} {k}s with alerts, down from {had[k]}" + (" (DOC's list had none we could join)"
                                                                     if not has[k] else "")
                for k in KINDS.values() if had[k] >= FLOOR and has[k] < KEEP * had[k]]
    if len(before) >= FLOOR and len(after) < KEEP * len(before):
        problems.append(f"{len(after)} features with alerts in all, down from {len(before)}")
    return problems


def write_atomic(path, data):
    """Temp file, fsync, rename, fsync the directory: a reader sees the old file or the new one, whole. The
    file is world-readable whatever the job's umask, since the server runs as another user."""
    path.parent.mkdir(parents=True, exist_ok=True)
    os.chmod(path.parent, 0o755)
    tmp = path.with_name(f".{path.name}.{os.getpid()}.tmp")
    try:
        with open(tmp, "wb") as out:
            out.write(data)
            out.flush()
            os.fchmod(out.fileno(), 0o644)
            os.fsync(out.fileno())
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)
    fd = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def prune(now):
    """Run directories older than KEEP_RUNS_DAYS; each is a few hundred KB of raw lists and a lock."""
    for run in sorted((fetch.DATA / "refresh").glob("2*T*Z")):
        try:
            when = dt.datetime.strptime(run.name, "%Y%m%dT%H%M%SZ").replace(tzinfo=dt.timezone.utc)
        except ValueError:
            continue
        if now - when > dt.timedelta(days=KEEP_RUNS_DAYS):
            shutil.rmtree(run)


def refresh(store, force=False, harvest=None, now=None):
    """`now` stands in for the clock in tests, as the run's start and the check's end."""
    started = now or dt.datetime.now(dt.timezone.utc)
    stamp = started.strftime("%Y%m%dT%H%M%SZ")
    live = Live(store)
    index = asset_index(base_features(live))
    out = fetch.DATA / "refresh" / stamp
    h = harvest
    if h is None:
        if out.exists():
            raise SystemExit(f"{out} exists: another refresh ran this second")
        h = fetch.Harvest(out / "raw")
        fetch.fetch_alerts(h, fetch.api_key())
    # The check is as fresh as its last answer from DOC, not as the run's start.
    checked = (now or dt.datetime.now(dt.timezone.utc)).strftime("%Y-%m-%dT%H:%M:%SZ")
    lists = read_lists(h)
    if set(lists) != set(KINDS):
        raise SystemExit(f"alert lists missing: {sorted(set(KINDS) - set(lists))}")
    features, counts = alert_features(lists, index)
    before, body = previous(store, live)
    problems = drops(before, features)
    if problems and not force:
        raise SystemExit("not replacing the live alerts (rerun with --force if DOC means it):\n  " +
                         "\n  ".join(problems))
    unchanged = body is not None and canonical(body["features"]) == canonical(features)
    new = {"schemaVersion": 1, "dataset": "doc-guide", "checkedAt": checked,
           # Kept from the check that first saw these features, so an unchanged run changes only checkedAt.
           "fetchedAt": body["fetchedAt"] if unchanged else fetched_at(h),
           "base": live.guide["snapshotDate"], "attribution": attribution(), "features": features}
    data = canonical(new)
    outcome = "unchanged" if unchanged else "forced" if problems else "changed"
    lock = {"name": f"doc-guide-alerts-{stamp}", "outcome": outcome, "checkedAt": checked,
            "fetchedAt": new["fetchedAt"], "base": new["base"], "release": live.release, "problems": problems,
            "harvest": {"manifestSha256": sha(h.manifest.read_bytes())},
            "live": {"bytes": len(data), "sha256": sha(data), "features": len(features),
                     "featuresSha256": sha(canonical(features)), "previousFeatures": len(before), **counts}}
    out.mkdir(parents=True, exist_ok=True)
    (out / "lock.json").write_text(json.dumps(lock, ensure_ascii=False, indent=1) + "\n")
    write_atomic(store / LIVE, data)
    (fetch.DATA / "refresh" / WROTE).write_text(f"{stamp} {sha(data)}\n")
    (fetch.DATA / "refresh" / "last-check.json").write_text(json.dumps(
        {k: lock[k] for k in ("checkedAt", "outcome", "release")} | {"run": stamp}, indent=1) + "\n")
    prune(started)
    return f"{outcome}: {len(features)} features with alerts in {store / LIVE} ({sha(data)[:12]})"


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="command", required=True)
    r = sub.add_parser("refresh")
    r.add_argument("--force", action="store_true", help="replace the live alerts even if they look wrong")
    args = ap.parse_args(argv)
    print(refresh(STORE, args.force))


if __name__ == "__main__":
    sys.exit(main())
