"""The DOC guide dataset: what DOC says about each hut, campsite and walk, joined to Bushline's DOC snapshot.

  doc_guide.py build --date D --doc-lock lock/doc-<date>.json   write the outputs and lock/doc-guide-D.json
  doc_guide.py check LOCK                                       rebuild and compare with a written lock

Inputs are the harvest in <data>/raw/D/ (doc_guide_fetch.py) and the photos encoded by doc_guide_photos.py.
Outputs go to <data>/out/D/: one GeoJSON file per kind, media/ holding exactly the linked AVIF objects, and
dataset.json for `assemble --dataset`. Text is DOC's own wording, restructured but never rewritten.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys
from pathlib import Path

import doc_guide_fetch as fetch
import doc_guide_parse as pages

ROOT = Path(__file__).resolve().parents[2]
DATA = fetch.DATA
NATIONAL = Path(os.environ.get("BUSHLINE_DOC_NATIONAL_DIR") or ROOT / "data/doc-national")
LOCKS = Path(__file__).resolve().parent / "lock"
LICENSOR = "Department of Conservation Te Papa Atawhai"
CC_BY = {"id": "CC-BY-4.0", "url": "https://creativecommons.org/licenses/by/4.0/"}
COPYRIGHT_PAGE = "https://www.doc.govt.nz/footer-links/copyright/"
# Photos Bushline may re-encode and redistribute, by the label DOC prints on each: its own images
# (CC BY 4.0 per its copyright page) and Creative Commons licences, or their national ports, that allow
# adaptation and any use.
# Non-commercial, no-derivatives, © and unlabelled photos are counted in the lock and left out.
REUSABLE = re.compile(r"^(DOC|CC-BY(-SA)?-\d\.\d(-[A-Z]{2})?|CC0-1\.0|PDM-1\.0)$")
# Details the API already gives as data; the page's copy of them would only repeat it.
API_DETAILS = {"HutCategory", "HutFacilities", "CampsiteCategory", "CampsiteFacilities", "Access", "Landscape",
               "DogsAllowed"}
VOLATILE = re.compile(r"\b(fees?|bookings?|prices?)\b", re.I)
KINDS = {"huts": "hut", "campsites": "campsite"}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode() + b"\n"


def compact(d):
    return {k: v for k, v in d.items() if v not in (None, "", [], {})}


def attribution(date):
    return (f"DOC hut, campsite and walk descriptions: © Crown copyright, {LICENSOR}, licensed for reuse under "
            f"CC BY 4.0 ({CC_BY['url']}). Taken from doc.govt.nz and DOC's API on {date} and may now be out of "
            "date; reformatted by Bushline. Photos are credited individually and were resized and re-encoded by "
            "Bushline.")


class Pages:
    """Parsed DOC pages by GUID, cached by page hash so a rebuild does not parse 2,600 pages again."""

    def __init__(self, harvest, cache_dir):
        self.h, self.cache = harvest, cache_dir
        cache_dir.mkdir(parents=True, exist_ok=True)

    def get(self, link):
        guid = fetch.page_guid(link)
        record = guid and self.h.done.get(f"pages/{guid}")
        if not record or record["status"] != 200:
            return None, None
        cached = self.cache / f"{record['sha256']}-v{pages.VERSION}.json"
        if cached.exists():
            page = json.loads(cached.read_text())
        else:
            page = pages.parse(self.h.read(f"pages/{guid}").decode("utf-8", "replace"))
            partial = cached.with_suffix(f".{os.getpid()}.tmp")
            partial.write_text(json.dumps(page, ensure_ascii=False))
            partial.replace(cached)
        return page, record.get("finalUrl") or record["url"]


def national(doc_lock, key):
    """Bushline's DOC snapshot, by DOC's numeric asset ID (the open data calls it SortField)."""
    path = NATIONAL / "out" / doc_lock["snapshot"] / doc_lock["outputs"][key]["file"]
    data = path.read_bytes()
    if sha(data) != doc_lock["outputs"][key]["sha256"]:
        raise SystemExit(f"{path} does not match {doc_lock['name']}")
    return {f["properties"]["rawProperties"].get("SortField"): f for f in json.loads(data)["features"]}


def wgs84(x, y):
    from rasterio.warp import transform
    lon, lat = transform("EPSG:2193", "EPSG:4326", [x], [y])
    return [round(lon[0], 6), round(lat[0], 6)]


def short_licence(licence):
    """`CC-BY-SA-3.0-NZ` -> `CC BY-SA 3.0 NZ`, as a one-line credit prints it."""
    if licence in ("CC0-1.0", "PDM-1.0"):
        return {"CC0-1.0": "CC0", "PDM-1.0": "Public domain"}[licence]
    m = re.fullmatch(r"CC-([A-Z-]+)-(\d\.\d)(?:-([A-Z]{2}))?", licence)
    return " ".join(x for x in ("CC", m[1], m[2], m[3]) if x)


def credit_line(credit, licence, doc_image):
    """The one short line a photo shows, e.g. "Jo Bloggs / DOC · CC BY 4.0"; the rest sits behind a tap."""
    who = "DOC" if doc_image and credit in (None, "DOC") else f"{credit} / DOC" if doc_image else credit
    return " · ".join(x for x in (who, short_licence(licence)) if x)


def plain(markup):
    return pages.clean(pages.text_of(pages.tree(markup or "")))


def page_fields(page, url, kind, media, stats):
    """The parts of a parsed page a feature carries: details, sections and the photos Bushline may show."""
    if not page:
        return {}
    # DOC prints a walk's distance under an icon, with no heading.
    label = lambda d: d["header"] or ("Distance" if "distance" in (d["name"] or d["icon"] or "").lower() else d["name"])
    keep = [d for d in page["details"] if kind == "walk" or (d["name"] not in API_DETAILS and d["header"])]
    details = [{"label": label(d), "lines": d["lines"]} for d in keep if label(d)]
    sections = [compact({"title": s["title"], "blocks": s["blocks"],
                         "volatile": bool(VOLATILE.search(s["title"] or "")) or None}) for s in page["sections"]]
    photos = []
    for p in page["photos"]:
        stats[p["licence"] or "unlabelled"] = stats.get(p["licence"] or "unlabelled", 0) + 1
        encoded = media.get(p["src"])
        if not REUSABLE.match(p["licence"] or "") or not encoded:
            continue
        doc_image = p["licence"] == "DOC"
        licence = CC_BY["id"] if doc_image else p["licence"]
        photos.append(compact({
            "title": p["title"], "alt": p["alt"], "credit": p["credit"], "creditUrl": p["creditUrl"],
            # DOC's label means its own image, which its copyright page licenses under CC BY 4.0.
            "licensor": LICENSOR if doc_image else None,
            "licence": licence, "attribution": credit_line(p["credit"], licence, doc_image),
            "licenceUrl": CC_BY["url"] if doc_image else p["licenceUrl"],
            "source": url,
            "variants": [{"name": v["name"], "w": v["w"], "h": v["h"], "bytes": v["bytes"],
                          "url": f"/v1/o/{v['sha256']}.avif"} for v in encoded["variants"]]}))
    return compact({"details": details, "sections": sections, "photos": photos, "body": page["body"]})


def place_features(h, kind_key, doc_lock, parsed, media, stats):
    kind, joined = KINDS[kind_key], national(doc_lock, kind_key)
    alerts = {a["assetId"]: a["alerts"] for a in json.loads(h.read(f"api/{kind_key}-alerts"))}
    features, alert_features, counts = [], [], {"listed": 0, "detail": 0, "joined": 0, "page": 0}
    for row in fetch.listed(h, kind_key):
        counts["listed"] += 1
        asset = row["assetId"]
        if h.done[f"api/{kind_key}/{asset}"]["status"] != 200:
            continue
        d = json.loads(h.read(f"api/{kind_key}/{asset}"))
        counts["detail"] += 1
        base = joined.get(asset)
        counts["joined"] += bool(base)
        fid = base["id"] if base else f"doc-asset:{asset}"
        page, url = parsed.get(d.get("staticLink"))
        counts["page"] += bool(page)
        props = compact({
            "kind": kind, "assetId": asset, "name": pages.clean(d.get("name") or row["name"]),
            "place": d.get("place"), "region": d.get("region"), "status": d.get("status"),
            "category": d.get("hutCategory") or d.get("campsiteCategory"), "bookable": d.get("bookable"),
            "bunks": d.get("numberOfBunks"), "roadEnd": d.get("proximityToRoadEnd"),
            "facilities": d.get("facilities"), "access": d.get("access"), "landscape": d.get("landscape"),
            "activities": d.get("activities"), "dogs": plain(d.get("dogsAllowed")),
            "poweredSites": d.get("numberOfPoweredSites"), "unpoweredSites": d.get("numberOfUnpoweredSites"),
            "intro": pages.clean(d.get("introduction") or "") or (page or {}).get("intro"),
            "url": url or (d.get("staticLink") or "").strip() or None,
            **page_fields(page, url, kind, media, stats)})
        # False and 0 are answers (not bookable, no powered sites), which `compact` would drop.
        for key, value in (("bookable", d.get("bookable")), ("poweredSites", d.get("numberOfPoweredSites"))):
            if value in (False, 0) and (key != "poweredSites" or kind == "campsite"):
                props[key] = value
        geometry = base["geometry"] if base else {"type": "Point", "coordinates": wgs84(d["x"], d["y"])}
        features.append({"type": "Feature", "id": fid, "geometry": geometry, "properties": props})
        if alerts.get(asset):
            alert_features.append({"type": "Feature", "id": fid, "geometry": None, "properties": {
                "kind": kind, "name": props["name"], "alerts": [
                    compact({"date": a.get("displayDate"), "heading": pages.clean(a.get("heading") or ""),
                             "blocks": pages.blocks(pages.tree(a.get("detail") or ""))}) for a in alerts[asset]]}})
    return features, alert_features, counts


def walk_features(h, parsed, media, stats):
    rows = []
    for name in sorted((n for n in h.done if n.startswith("arcgis/walks-page-")), key=lambda n: (len(n), n)):
        rows += json.loads(h.read(name))["features"]
    features, seen, counts = [], set(), {"listed": len(rows), "page": 0, "duplicates": 0, "unlinked": 0}
    for f in sorted(rows, key=lambda f: f["properties"]["OBJECTID"]):
        raw = f["properties"]
        guid = fetch.page_guid(raw.get("walkingAndTrampingWebPage"))
        if not guid or not f.get("geometry"):
            counts["unlinked"] += 1
            continue
        if guid in seen:
            counts["duplicates"] += 1
            continue
        seen.add(guid)
        page, url = parsed.get(raw["walkingAndTrampingWebPage"])
        counts["page"] += bool(page)
        props = compact({
            "kind": "walk", "name": pages.clean(raw.get("name") or ""), "difficulty": raw.get("difficulty"),
            "time": raw.get("completionTime"),
            "intro": (page or {}).get("intro") or pages.clean(raw.get("introduction") or ""),
            "url": url or raw["walkingAndTrampingWebPage"].strip(),
            **page_fields(page, url, "walk", media, stats)})
        features.append({"type": "Feature", "id": f"doc-walk:{guid}", "geometry": f["geometry"], "properties": props})
    return sorted(features, key=lambda f: f["id"]), counts


def load_media(date, part="photos"):
    """What doc_guide_photos.py recorded: the encoded `photos` by source path, or the `encoder` used."""
    path = DATA / "work" / date / "photos.json"
    return json.loads(path.read_text())[part] if path.exists() else {}


def wanted_photos(date):
    """Every reusable gallery photo on a harvested page, as {src: page url}, for doc_guide_photos.py."""
    h = fetch.Harvest(DATA / "raw" / date)
    parsed, out = Pages(h, DATA / "work/parsed"), {}
    for name, record in sorted(h.done.items()):
        if name.startswith("pages/") and record["status"] == 200:
            page, url = parsed.get(record["url"])
            for p in page["photos"]:
                if REUSABLE.match(p["licence"] or ""):
                    out.setdefault(p["src"], url)
    return out


def build(date, doc_lock):
    h = fetch.Harvest(DATA / "raw" / date)
    parsed, media, stats = Pages(h, DATA / "work/parsed"), load_media(date), {}
    out_dir = DATA / "out" / date
    out_dir.mkdir(parents=True, exist_ok=True)
    files, counts, alerts = {}, {}, []
    for key in KINDS:
        files[key], found, counts[key] = place_features(h, key, doc_lock, parsed, media, stats)
        alerts += found
    files["walks"], counts["walks"] = walk_features(h, parsed, media, stats)
    files["alerts"] = sorted(alerts, key=lambda f: f["id"])
    for key in KINDS:
        files[key].sort(key=lambda f: f["id"])
    outputs, linked = {}, set()
    for key, features in files.items():
        data = canonical({"type": "FeatureCollection", "features": features})
        linked |= set(re.findall(rb"/v1/o/([0-9a-f]{64})\.avif", data))
        (out_dir / f"guide-{key}.geojson").write_bytes(data)
        outputs[key] = {"file": f"guide-{key}.geojson", "bytes": len(data), "sha256": sha(data),
                        "features": len(features), **counts.get(key, {})}
    media_dir, total = out_dir / "media", 0
    shutil.rmtree(media_dir, ignore_errors=True)
    media_dir.mkdir()
    for digest in sorted(x.decode() for x in linked):
        source = DATA / "work/avif" / f"{digest}.avif"
        if sha(source.read_bytes()) != digest:
            raise SystemExit(f"{source} is not the object its name hashes to")
        shutil.copyfile(source, media_dir / source.name)
        total += source.stat().st_size
    published = sum(len(f["properties"].get("photos", [])) for key in files for f in files[key])
    return {"outputs": outputs, "photos": {"seenByLabel": dict(sorted(stats.items())), "published": published},
            "media": {"objects": len(linked), "bytes": total,
                      "sha256": sha("\n".join(sorted(x.decode() for x in linked)).encode())}}


def sources(lock):
    common = {"licensors": [LICENSOR], "producers": [], "licence": CC_BY["id"], "licenceUrl": CC_BY["url"],
              "copyright": "Crown", "acquiredAt": lock["fetchFinished"], "lock": lock["name"]}
    return [{"id": "doc-api", "title": "DOC API: huts, campsites and alerts", "url": fetch.API, **common},
            {"id": "doc-web", "title": "DOC website pages", "url": COPYRIGHT_PAGE, **common},
            {"id": "doc-walks", "title": "DOC Walking Experiences", "url": fetch.WALKS + "/0",
             "itemUrl": f"https://www.arcgis.com/home/item.html?id={fetch.WALKS_ITEM}", **common},
            {"id": "doc-photos", "title": "Photos from DOC web pages, each credited and licensed in its record",
             "url": COPYRIGHT_PAGE, **common, "licence": "CC BY 4.0 or the Creative Commons licence named per photo"}]


def write_dataset(lock, out_dir):
    config = {"id": "doc-guide", "name": "DOC hut, campsite and walk guide", "snapshotDate": lock["snapshot"],
              "attribution": lock["attribution"], "sources": sources(lock),
              "files": [{"id": key, "path": str(out_dir / o["file"])} for key, o in lock["outputs"].items()]}
    if lock["media"]["objects"]:
        config["media"] = {"dir": str(out_dir / "media")}
    (out_dir / "dataset.json").write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n")


def harvest_summary(date):
    h = fetch.Harvest(DATA / "raw" / date)
    records = sorted(h.done.values(), key=lambda r: r["name"])
    by = {}
    for r in records:
        group = by.setdefault(r["name"].split("/")[0], {})
        group[str(r["status"])] = group.get(str(r["status"]), 0) + 1
    listing = "".join(f"{r['name']} {r['status']} {r['sha256']}\n" for r in records)
    times = sorted(r["fetchedAt"] for r in records)
    return {"responses": by, "manifestSha256": sha(listing.encode()), "fetchStarted": times[0], "fetchFinished": times[-1]}


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="command", required=True)
    b = sub.add_parser("build")
    b.add_argument("--date", required=True)
    b.add_argument("--doc-lock", required=True)
    b.add_argument("--no-photos", action="store_true", help="build without photos on purpose")
    sub.add_parser("check").add_argument("lock")
    args = ap.parse_args(argv)
    if args.command == "build":
        if not args.no_photos and not (DATA / "work" / args.date / "photos.json").exists():
            raise SystemExit(f"no photos encoded for {args.date}: run doc_guide_photos.py, or pass --no-photos")
        doc_lock = json.loads(Path(args.doc_lock).read_text())
        harvest = harvest_summary(args.date)
        lock = {"name": f"doc-guide-{args.date}", "snapshot": args.date, "docLock": doc_lock["name"],
                "fetchStarted": harvest.pop("fetchStarted"), "fetchFinished": harvest.pop("fetchFinished"),
                "harvest": harvest, "licence": CC_BY, "attribution": attribution(args.date),
                "photoPolicy": REUSABLE.pattern, "normaliser": "tooling/maps/doc_guide.py",
                "encoder": load_media(args.date, "encoder"), **build(args.date, doc_lock)}
        (LOCKS / f"{lock['name']}.json").write_text(json.dumps(lock, ensure_ascii=False, indent=1) + "\n")
        write_dataset(lock, DATA / "out" / args.date)
        print(json.dumps({k: lock[k] for k in ("outputs", "photos", "media")}, indent=1))
    else:
        lock = json.loads(Path(args.lock).read_text())
        doc_lock = json.loads((LOCKS / f"{lock['docLock']}.json").read_text())
        if harvest_summary(lock["snapshot"])["manifestSha256"] != lock["harvest"]["manifestSha256"]:
            raise SystemExit("the harvest on disk is not the one this lock pins")
        rebuilt = build(lock["snapshot"], doc_lock)
        if any(rebuilt[k] != lock[k] for k in rebuilt):
            raise SystemExit(f"rebuild differs from the lock:\n{json.dumps(rebuilt, indent=1)}")
        write_dataset(lock, DATA / "out" / lock["snapshot"])
        print(f"{lock['name']}: outputs match the lock")


if __name__ == "__main__":
    sys.exit(main())
