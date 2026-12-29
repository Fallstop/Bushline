"""NZ Gazetteer place names as a dated, pinned `places` dataset (schema: docs/gazetteer.md).

  gazetteer.py snapshot     fetch gaz.csv once, pin it in lock/gazetteer-<date>.json, build
  gazetteer.py build LOCK   rebuild from the pinned raw CSV and check the outputs match the lock

Raw CSV goes to data/gazetteer/raw/<date>/ and outputs to data/gazetteer/out/<date>/ (both ignored).
Outputs are a pure function of the raw CSV bytes, so a rebuild is byte-identical.
"""
import argparse
import csv
import datetime as dt
import hashlib
import io
import json
import math
import re
import sys
import unicodedata
import urllib.request
from pathlib import Path
from zoneinfo import ZoneInfo

import dataset_zstd

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data/gazetteer"
LOCKS = Path(__file__).resolve().parent / "lock"
URL = "https://gazetteer.linz.govt.nz/gaz.csv"
USER_AGENT = "Bushline-gazetteer-snapshot/1.0 (one request per snapshot)"
LIMIT = 256 * 1024**2
LICENSOR = "Toitū Te Whenua Land Information New Zealand"
LICENCE = {"id": "CC-BY-4.0", "url": "https://creativecommons.org/licenses/by/4.0/"}
PRECISION = 6
# Columns the build relies on; a schema change upstream needs a human look before re-publishing.
COLUMNS = ("name_id", "name", "status", "feat_id", "feat_type", "land_district", "crd_datum", "crd_latitude",
           "crd_longitude", "geom_type", "maori_name", "gebco", "scufn", "info_description", "info_note", "feat_note")
NZ = ZoneInfo("Pacific/Auckland")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def attribution(date):
    # LINZ gives no Gazetteer-specific wording; this is its sentence for adapted LINZ data (linz.govt.nz/copyright),
    # plus LINZ's own caveat from its place-names page.
    return (f"Place names: this work includes {LICENSOR} data from the New Zealand Gazetteer, which are licensed by "
            f"{LICENSOR} for re-use under the Creative Commons Attribution 4.0 International licence "
            f"({LICENCE['url']}). Taken on {date} and may now be out of date; reformatted by Bushline. Not all names "
            "are official, and not all Māori place names have been reviewed for correct spelling.")


OPEN_SEA = {"Sea", "Marine Feature", "Marine Reserve"}  # offshore by nature: kept, but never "land"
# LINZ's own description marks undersea features that carry land-type names (Twin Hill, Ruatōria Re-entrant).
UNDERSEA_TEXT = re.compile(r"\b(undersea|submarine|sea ?floor|continental (shelf|slope)|abyssal|seamount|shelf break"
                           r"|sea ?valleys?|re-entrant)\b|^\s*[\w ]+ (shelf|slope)\."
                           r"|\bdepths? (of )?(about |approximately )?\d[\d,.]*( ?(-|–|to) ?\d[\d,.]*)? ?m\b", re.I)
SEAFLOOR_TYPES = {"Fan"}  # rarely on land; Thompson Fan is offshore
NEAR_LAND_KM = 5.0  # register features this close to a named land feature are coastal (harbour banks, fiord basins)


def kept(r):
    return (r["crd_datum"] == "NZGD2000" and float(r["crd_latitude"]) > -60
            and r["status"] != "Unofficial Discontinued" and r["name"].strip())


def in_register(names):
    """Any name in the undersea-names register (gebco Y/N/No, or a scufn reference)."""
    return any(r["gebco"].strip() or r["scufn"].strip() for r in names)


def described_undersea(names):
    return any(UNDERSEA_TEXT.search(r["name"]) or UNDERSEA_TEXT.search(t)
               for r in names for t in (r["info_description"], r["info_note"], r["feat_note"]))


def km_to_nearest(point, others):
    """Distance from (lon, lat) to the nearest of `others` [(lon, lat)], equirectangular (fine below ~50 km)."""
    lon, lat = point
    k = math.cos(math.radians(lat)) * 111.32
    return min(math.hypot((o[0] - lon) * k, (o[1] - lat) * 110.57) for o in others)


# Among unofficial names, the recorded one is what maps and signs show; collected and original names were
# bulk-loaded later, so their higher name_id says nothing about which is current.
UNOFFICIAL = {"Unofficial Recorded": 1, "Unofficial Collected": 2, "Unofficial Original Māori Name": 3,
              "Unofficial Original Moriori Name": 3}
REPLACED = 9


def rank(r):
    """Official names first, then recorded, collected and original names; replaced last; newest record first."""
    tier = 0 if r["status"].startswith("Official") else UNOFFICIAL.get(r["status"], REPLACED)
    return tier, -int(r["name_id"])


def features(raw):
    """FeatureCollection bytes and counts from the raw CSV bytes."""
    reader = csv.DictReader(io.StringIO(raw.decode("utf-8-sig")))
    missing = [c for c in COLUMNS if c not in (reader.fieldnames or [])]
    if missing:
        raise SystemExit(f"gaz.csv lacks columns {missing}; review the schema before building")
    rows = list(reader)
    by_feature = {}
    for r in rows:
        by_feature.setdefault(r["feat_id"], []).append(r)
    def point(names):
        return float(names[0]["crd_longitude"]), float(names[0]["crd_latitude"])

    # "Land" excludes seafloor types even when LINZ left a feature unflagged (Kahutara Spur): a type is seafloor when
    # most of its features are in the register. Hills, ridges and valleys appear there too but are mostly on land.
    share = {}
    for v in by_feature.values():
        t = share.setdefault(v[0]["feat_type"], [0, 0])
        t[in_register(v)] += 1
    seafloor = {t for t, (dry, wet) in share.items() if wet > dry} | SEAFLOOR_TYPES
    wet = {f for f, v in by_feature.items() if v[0]["feat_type"] not in OPEN_SEA
           and (in_register(v) or v[0]["feat_type"] in seafloor or described_undersea(v))}
    land = [point(v) for f, v in by_feature.items()
            if f not in wet and v[0]["feat_type"] not in OPEN_SEA and any(kept(r) for r in v)]
    out, undersea_dropped = [], 0
    for fid in sorted(by_feature, key=lambda f: (len(f), f)):
        v = by_feature[fid]
        if fid in wet and any(kept(r) for r in v) \
                and km_to_nearest(point(v), land) > NEAR_LAND_KM:
            undersea_dropped += 1
            continue
        names = sorted((r for r in by_feature[fid] if kept(r)), key=rank)
        if not names or rank(names[0])[0] == REPLACED:  # only replaced names left: no name in use
            continue
        main, rest = names[0], names[1:]
        props = {"name": unicodedata.normalize("NFC", main["name"].strip()),
                 "official": main["status"].startswith("Official"), "status": main["status"],
                 "type": main["feat_type"], "geom": main["geom_type"].lower()}
        if main["land_district"].strip():
            props["district"] = main["land_district"].strip()
        if main["maori_name"].strip():
            props["maoriName"] = main["maori_name"].strip()
        alt = [{"name": unicodedata.normalize("NFC", r["name"].strip()), "status": r["status"]} for r in rest]
        if alt:
            props["alt"] = alt
        lon, lat = round(float(main["crd_longitude"]), PRECISION), round(float(main["crd_latitude"]), PRECISION)
        out.append({"type": "Feature", "id": fid, "geometry": {"type": "Point", "coordinates": [lon, lat]},
                    "properties": props})
    body = json.dumps({"type": "FeatureCollection", "features": out}, ensure_ascii=False,
                      separators=(",", ":")).encode() + b"\n"
    return body, {"rows": len(rows), "features": len(out), "official": sum(f["properties"]["official"] for f in out),
                  "undersea": undersea_dropped}


def write_outputs(lock):
    date = lock["snapshotDate"]
    raw = (DATA / "raw" / date / "gaz.csv").read_bytes()
    if sha(raw) != lock["source"]["sha256"]:
        raise SystemExit("raw gaz.csv does not match the lock")
    body, counts = features(raw)
    out = DATA / "out" / date
    out.mkdir(parents=True, exist_ok=True)
    (out / "places.geojson").write_bytes(body)
    source = {"id": "nz-gazetteer", "title": "New Zealand Gazetteer", "licensors": [LICENSOR], "producers": [],
              "licence": LICENCE["id"], "licenceUrl": LICENCE["url"], "copyright": "Crown",
              "url": URL, "acquiredAt": lock["source"]["acquiredAt"], "sourceRows": counts["rows"],
              "lock": lock["name"]}
    config = {"id": "places", "name": "NZ Gazetteer place names", "snapshotDate": date,
              "attribution": attribution(date), "sources": [source],
              "files": [{"id": "places", "path": str(out / "places.geojson")}]}
    dataset_zstd.beside(f["path"] for f in config["files"])
    (out / "dataset.json").write_text(json.dumps(config, ensure_ascii=False, indent=1) + "\n")
    return {"sha256": sha(body), "bytes": len(body), **counts}


def snapshot():
    req = urllib.request.Request(URL, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=300) as r:
        raw = r.read(LIMIT + 1)
    if len(raw) > LIMIT:
        raise SystemExit("gaz.csv exceeds the size limit")
    now = dt.datetime.now(dt.timezone.utc)
    date = now.astimezone(NZ).date().isoformat()
    (DATA / "raw" / date).mkdir(parents=True, exist_ok=True)
    (DATA / "raw" / date / "gaz.csv").write_bytes(raw)
    return pin(date, now.strftime("%Y-%m-%dT%H:%M:%SZ"))


def pin(date, acquired):
    raw = (DATA / "raw" / date / "gaz.csv").read_bytes()
    lock = {"schemaVersion": 1, "name": f"gazetteer-{date}", "snapshotDate": date,
            "source": {"url": URL, "acquiredAt": acquired, "sha256": sha(raw), "bytes": len(raw)}}
    lock["output"] = write_outputs(lock)
    (LOCKS / f"{lock['name']}.json").write_text(json.dumps(lock, indent=1) + "\n")
    return lock


def build(path):
    lock = json.loads(Path(path).read_text())
    got = write_outputs(lock)
    if got != lock["output"]:
        raise SystemExit(f"rebuilt output differs from the lock: {got} != {lock['output']}")
    return lock


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("snapshot")
    p = sub.add_parser("pin", help="pin an already-fetched raw CSV: DATE ACQUIRED_UTC")
    p.add_argument("date")
    p.add_argument("acquired")
    b = sub.add_parser("build")
    b.add_argument("lock")
    a = ap.parse_args()
    lock = snapshot() if a.cmd == "snapshot" else pin(a.date, a.acquired) if a.cmd == "pin" else build(a.lock)
    print(json.dumps(lock["output"]), file=sys.stderr)


if __name__ == "__main__":
    main()
