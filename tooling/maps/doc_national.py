"""National DOC tracks, huts and campsites as dated, pinned snapshots.

  doc_national.py snapshot            fetch all three layers once, pin them in lock/doc-<date>.json, build
  doc_national.py build LOCK          rebuild from the pinned raw pages and check the outputs match the lock

Raw pages go to data/doc-national/raw/<date>/ and outputs to data/doc-national/out/<date>/ (both ignored).
Outputs are a pure function of the raw page bytes, so a rebuild is byte-identical.
"""
import argparse
import datetime as dt
import hashlib
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from zoneinfo import ZoneInfo

import dataset_zstd

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data/doc-national"
LOCKS = Path(__file__).resolve().parent / "lock"
SERVICE = "https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_{}_Open_Data/FeatureServer/0"
ITEM = "https://www.arcgis.com/sharing/rest/content/items/{}?f=json"
LAYERS = {  # file id -> (service name, ArcGIS item, geometry types accepted)
    "tracks": ("Tracks", "8de802e1239c4906947c3b4b8a98c1e3", {"LineString", "MultiLineString"}),
    "huts": ("Huts", "9a10bbf719b34e08989962db3c130cb4", {"Point"}),
    "campsites": ("Campsites", "c3a9b585768347e1aaee0a86c7c623f0", {"Point"}),
}
USER_AGENT = "Bushline-DOC-snapshot/1.0 (one sequential pass per snapshot)"
PAUSE_S = 1.0
PAGE_LIMIT = 64 * 1024**2
# Six decimals is about 0.1 m, far finer than DOC's stated capture accuracy; full precision is 1.6x larger.
PRECISION = 6
LICENCE = {"id": "CC-BY-4.0", "url": "https://creativecommons.org/licenses/by/4.0/"}
# Phrases the item licence text must still contain; a change needs a human licence review.
LICENCE_MARKERS = ("Creative Commons Attribution 4.0 International", "attribution-4-0-international",
                   "acknowledge the Crown copyright")
LICENSOR = "Department of Conservation Te Papa Atawhai"
NZ = ZoneInfo("Pacific/Auckland")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def utc(epoch_ms=None):
    t = dt.datetime.now(dt.timezone.utc) if epoch_ms is None else dt.datetime.fromtimestamp(epoch_ms / 1000, dt.timezone.utc)
    return t.strftime("%Y-%m-%dT%H:%M:%SZ")


def attribution(date):
    # DOC's licence text asks for the Crown copyright, a written (not logo) credit to DOC, the date the
    # data was acquired and a note that it may be out of date; CC BY 4.0 asks to indicate changes.
    return (f"DOC tracks, huts and campsites: © Crown copyright, {LICENSOR}, licensed for reuse under "
            f"CC BY 4.0 ({LICENCE['url']}). Taken from DOC open data on {date} and may now be out of date; "
            "reformatted by Bushline.")


class Fetcher:
    """Sequential, paced GETs; every response body is kept verbatim and recorded for the lock."""

    def __init__(self, raw_dir, opener=urllib.request.urlopen, sleep=time.sleep):
        self.raw, self.opener, self.sleep, self.requests = raw_dir, opener, sleep, []
        raw_dir.mkdir(parents=True, exist_ok=True)

    def get(self, name, url):
        for attempt in range(5):
            if self.requests or attempt:
                self.sleep(PAUSE_S)
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "identity"})
            try:
                with self.opener(req, timeout=120) as r:
                    body = r.read(PAGE_LIMIT + 1)
                break
            except urllib.error.HTTPError as e:
                if e.code not in (429, 500, 502, 503, 504) or attempt == 4:
                    raise
                retry = e.headers.get("Retry-After", "")
                self.sleep(int(retry) if retry.isdigit() else 2 ** attempt * 5)
        if len(body) > PAGE_LIMIT:
            raise ValueError(f"{url}: response over {PAGE_LIMIT} bytes")
        value = json.loads(body)
        if isinstance(value, dict) and "error" in value:
            raise ValueError(f"{url}: {value['error']}")
        (self.raw / f"{name}.json").write_bytes(body)
        self.requests.append({"name": name, "url": url, "fetchedAt": utc(), "bytes": len(body), "sha256": sha(body)})
        return value


def query(base, **params):
    return base + "/query?" + urllib.parse.urlencode({"where": "1=1", **params})


def licence_evidence(item):
    text = item.get("licenseInfo") or ""
    missing = [m for m in LICENCE_MARKERS if m not in text]
    if missing:
        raise SystemExit(f"item {item.get('id')} licence text changed (missing {missing}); review it by hand")
    return {"licenseInfoSha256": sha(text.encode()), "accessInformation": item.get("accessInformation"),
            "statesCcBy40": True, "showsCcBy30Badge": "/l/by/3.0/" in text,
            "itemModified": utc(item["modified"])}


def fetch_layer(f, key):
    service, item_id, _ = LAYERS[key]
    base = SERVICE.format(service)
    meta = f.get(f"{key}-layer", base + "?f=json")
    if meta.get("serviceItemId") != item_id:
        raise SystemExit(f"{key}: service item is {meta.get('serviceItemId')}, expected {item_id}")
    item = f.get(f"{key}-item", ITEM.format(item_id))
    oid = meta["objectIdField"]
    count = f.get(f"{key}-count", query(base, returnCountOnly="true", f="json"))["count"]
    ids = sorted(f.get(f"{key}-ids", query(base, returnIdsOnly="true", f="json"))["objectIds"] or [])
    if len(ids) != count or len(set(ids)) != count:
        raise SystemExit(f"{key}: {count} counted but {len(ids)} IDs listed")
    size, pages, seen = meta["maxRecordCount"], [], []
    for offset in range(0, count, size):
        name = f"{key}-page-{offset}"
        page = f.get(name, query(base, outFields="*", outSR=4326, f="geojson", returnGeometry="true",
                                 geometryPrecision=PRECISION,
                                 orderByFields=f"{oid} ASC", resultOffset=offset, resultRecordCount=size))
        seen += [x["properties"][oid] for x in page["features"]]
        pages.append(name)
    if sorted(seen) != ids:
        raise SystemExit(f"{key}: pages returned {len(seen)} features, not exactly the {count} listed IDs")
    after = sorted(f.get(f"{key}-ids-after", query(base, returnIdsOnly="true", f="json"))["objectIds"] or [])
    meta_after = f.get(f"{key}-layer-after", base + "?f=json")
    if after != ids or meta_after.get("editingInfo") != meta.get("editingInfo"):
        raise SystemExit(f"{key}: DOC changed during the snapshot; take a fresh one")
    return {"service": base, "itemId": item_id, "itemUrl": f"https://www.arcgis.com/home/item.html?id={item_id}",
            "title": item["title"], "objectIdField": oid, "geometryPrecision": PRECISION, "count": count, "pageSize": size, "pages": pages,
            "objectIdsSha256": sha(json.dumps(ids).encode()),
            "dataLastEditDate": utc(meta["editingInfo"]["dataLastEditDate"]),
            "licence": licence_evidence(item)}


def characteristics(raw):
    from doc import characteristics as grouped  # the fixture's grouping, so both parse alike
    return grouped(raw)


def check_geometry(geometry, allowed, where):
    kind = geometry and geometry.get("type")
    if kind not in allowed:
        raise ValueError(f"{where}: geometry {kind} not in {sorted(allowed)}")
    c = geometry["coordinates"]
    for line in {"Point": [[c]], "LineString": [c], "MultiLineString": c}[kind]:
        if kind != "Point" and len(line) < 2:
            raise ValueError(f"{where}: line part with fewer than two positions")
        for p in line:
            if not (-180 <= p[0] <= 180 and -90 <= p[1] <= 90):
                raise ValueError(f"{where}: position {p} outside WGS84")


def normalise(feature, key):
    raw = feature["properties"]
    floc, gid = raw.get("FlocID"), raw.get("GlobalID")
    if not floc or not gid:
        raise ValueError(f"{key} OBJECTID {raw.get('OBJECTID')}: no stable DOC asset identity")
    check_geometry(feature.get("geometry"), LAYERS[key][2], f"{key} {floc}")
    quality = {k: v for k, v in raw.items() if any(s in k for s in ("Accuracy", "GISStatus", "GeometrySource"))}
    return {"type": "Feature", "id": "doc:" + floc, "geometry": feature["geometry"],
            "properties": {"provider": "DOC", "assetId": floc, "globalId": gid, "name": raw.get("TechObjectName"),
                           "kind": key, "characteristics": characteristics(raw), "quality": quality,
                           "rawProperties": raw, "clipped": False, "routeComplete": False,
                           "geometryRole": "independent-source-asset"}}


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode() + b"\n"


def collapse(features, key):
    """DOC lists a few assets twice: one FlocID, identical geometry, different GlobalIDs. Keep the most
    complete record (then the lowest OBJECTID) and report the rest; differing geometry is a real collision."""
    by_id = {}
    for x in features:
        by_id.setdefault(x["id"], []).append(x)
    kept, dropped = [], []
    for fid, group in sorted(by_id.items()):
        if any(x["geometry"] != group[0]["geometry"] for x in group):
            raise ValueError(f"{key}: FlocID collision with differing geometry: {fid}")
        group.sort(key=lambda x: (-sum(v is not None for v in x["properties"]["rawProperties"].values()),
                                  x["properties"]["rawProperties"]["OBJECTID"]))
        kept.append(group[0])
        if len(group) > 1:
            dropped.append({"id": fid, "kept": group[0]["properties"]["globalId"],
                            "dropped": [x["properties"]["globalId"] for x in group[1:]]})
    return kept, dropped


def build_layer(raw_dir, key, entry):
    features = []
    for name in entry["pages"]:
        features += [normalise(x, key) for x in json.loads((raw_dir / f"{name}.json").read_bytes())["features"]]
    if len(features) != entry["count"]:
        raise ValueError(f"{key}: {len(features)} features, lock says {entry['count']}")
    if len({x["properties"]["globalId"] for x in features}) != len(features):
        raise ValueError(f"{key}: GlobalID collision")
    features, duplicates = collapse(features, key)
    return canonical({"type": "FeatureCollection", "features": features}), features, duplicates


def stats(key, features):
    out = {"features": len(features)}
    if key == "tracks":
        out["vertices"] = sum(len(p) for x in features for p in (
            [x["geometry"]["coordinates"]] if x["geometry"]["type"] == "LineString" else x["geometry"]["coordinates"]))
    return out


def build(lock, raw_dir, out_dir):
    """Verify raw pages against the lock, then write the GeoJSON outputs; returns their records."""
    pinned = {r["name"]: r for r in lock["requests"]}
    for name, r in pinned.items():
        body = (raw_dir / f"{name}.json").read_bytes()
        if sha(body) != r["sha256"] or len(body) != r["bytes"]:
            raise SystemExit(f"raw page {name} does not match the lock")
    out_dir.mkdir(parents=True, exist_ok=True)
    outputs = {}
    for key, entry in lock["layers"].items():
        data, features, duplicates = build_layer(raw_dir, key, entry)
        path = out_dir / f"doc-{key}.geojson"
        path.write_bytes(data)
        outputs[key] = {"file": path.name, "bytes": len(data), "sha256": sha(data), **stats(key, features),
                        "duplicatesDropped": duplicates}
    return outputs


def sources(lock):
    return [{"id": f"doc-{key}", "title": e["title"], "licensors": [LICENSOR], "producers": [],
             "licence": LICENCE["id"], "licenceUrl": LICENCE["url"], "copyright": "Crown",
             "url": e["service"], "itemUrl": e["itemUrl"], "acquiredAt": lock["fetchFinished"],
             "dataLastEditDate": e["dataLastEditDate"], "sourceFeatures": e["count"], "lock": lock["name"]}
            for key, e in lock["layers"].items()]


def dataset_config(lock, out_dir):
    """The `assemble --dataset` input for this snapshot; paths are local and absolute."""
    return {"id": "doc", "name": "DOC tracks, huts and campsites", "snapshotDate": lock["snapshot"],
            "attribution": lock["attribution"], "sources": sources(lock),
            "files": [{"id": key, "path": str(out_dir / f"doc-{key}.geojson")} for key in lock["layers"]]}


def write_dataset(lock, out_dir):
    config = dataset_config(lock, out_dir)
    dataset_zstd.beside(f["path"] for f in config["files"])
    (out_dir / "dataset.json").write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n")


def snapshot():
    started = dt.datetime.now(dt.timezone.utc)
    date = started.astimezone(NZ).date().isoformat()
    name = f"doc-{date}"
    if (LOCKS / f"{name}.json").exists():
        raise SystemExit(f"lock {name} exists; locks are immutable once written")
    raw_dir, out_dir = DATA / "raw" / date, DATA / "out" / date
    f = Fetcher(raw_dir)
    layers = {key: fetch_layer(f, key) for key in LAYERS}
    lock = {"name": name, "snapshot": date, "fetchStarted": started.strftime("%Y-%m-%dT%H:%M:%SZ"),
            "fetchFinished": utc(), "licence": LICENCE, "attribution": attribution(date),
            "normaliser": "tooling/maps/doc_national.py", "layers": layers, "requests": f.requests}
    lock["outputs"] = build(lock, raw_dir, out_dir)
    LOCKS.mkdir(exist_ok=True)
    (LOCKS / f"{name}.json").write_text(json.dumps(lock, ensure_ascii=False, indent=1) + "\n")
    write_dataset(lock, out_dir)
    print(json.dumps(lock["outputs"], indent=1))


def rebuild(lock_path):
    lock = json.loads(Path(lock_path).read_text())
    out_dir = DATA / "out" / lock["snapshot"]
    outputs = build(lock, DATA / "raw" / lock["snapshot"], out_dir)
    if outputs != lock["outputs"]:
        raise SystemExit(f"rebuild differs from the lock:\n{json.dumps(outputs, indent=1)}")
    write_dataset(lock, out_dir)
    print(f"{lock['name']}: outputs match the lock; dataset config {out_dir / 'dataset.json'}")


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="command", required=True)
    sub.add_parser("snapshot")
    sub.add_parser("build").add_argument("lock")
    args = ap.parse_args(argv)
    snapshot() if args.command == "snapshot" else rebuild(args.lock)


if __name__ == "__main__":
    sys.exit(main())
