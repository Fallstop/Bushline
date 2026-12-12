"""Prepare opt-in Android replay inputs without putting national data in the app or git."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re

DEFAULT = Path(__file__).resolve().parents[2] / "build" / "reference-fixture"


def checked(data, record):
    if len(data) != record["bytes"] or hashlib.sha256(data).hexdigest() != record["sha256"]:
        raise ValueError("Size or SHA-256 mismatch for " + record["sha256"])
    return data


def prepare(store, out):
    current = json.loads((store / "current.json").read_bytes())
    release = current["release"]
    if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{0,63}", release):
        raise ValueError("Invalid release identifier")
    descriptors = {item["id"]: item for item in current["datasets"]}
    android = out / "assets" / "reference"
    geometry = out / "geometry"
    guide = out / "guide"
    for directory in (android, geometry, guide):
        directory.mkdir(parents=True, exist_ok=True)
    keep = set()
    for name in ("doc", "doc-guide"):
        path = store / "releases" / release / "datasets" / f"{name}.json"
        raw = checked(path.read_bytes(), descriptors[name])
        (android / path.name).write_bytes(raw)
        descriptor = json.loads(raw)
        for entry in descriptor["files"]:
            key = entry["sha256"]
            if not re.fullmatch(r"[0-9a-f]{64}", key):
                raise ValueError("Invalid object key")
            packed = checked((store / "dataset-objects" / (key + ".geojson.gz")).read_bytes(), entry)
            plain = checked(gzip.decompress(packed), entry["content"])
            (android / key).write_bytes(packed)
            keep.add(key)
            if name == "doc" and entry["id"] in {"tracks", "huts", "campsites"}:
                (geometry / (entry["id"] + ".geojson")).write_bytes(plain)
            elif name == "doc-guide" and entry["id"] in {"huts", "campsites", "walks", "alerts"}:
                (guide / ("guide-" + entry["id"] + ".geojson")).write_bytes(plain)
            print(f"{name}/{entry['id']}: {len(plain):,} bytes, {len(packed):,} packed")
    print(f"Prepared {release} ({len(keep)} objects) in {out}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("store", type=Path, help="Tile store with current.json, releases/ and dataset-objects/")
    parser.add_argument("--out", type=Path, default=DEFAULT)
    args = parser.parse_args()
    prepare(args.store, args.out)
