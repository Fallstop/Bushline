"""Snapshot IDs/count first, then reconcile bounded pages; preserve independent segments."""
import json
import re
from urllib.parse import urlencode
from shapely.geometry import box, mapping, shape
from common import BBOX, DATA, dump, json_fetch, now

ITEMS = {"Tracks": "8de802e1239c4906947c3b4b8a98c1e3", "Huts": "9a10bbf719b34e08989962db3c130cb4"}


def characteristics(properties):
    result = {}
    for key, name in properties.items():
        match = re.fullmatch(r"CharName(\d+)", key)
        if match and name:
            result.setdefault(str(name).strip(), []).append(properties.get("CharValue" + match[1]))
    return result


def normalize(feature, kind):
    raw = feature["properties"]
    if not raw.get("FlocID") or not raw.get("GlobalID"):
        raise ValueError("Missing stable DOC asset identity")
    original = shape(feature["geometry"])
    if not original.is_valid or original.is_empty:
        raise ValueError("Invalid source geometry; do not silently repair")
    clipped = original.intersection(box(*BBOX))
    if clipped.is_empty:
        raise ValueError("Envelope query returned geometry outside fixture")
    quality = {k: v for k,v in raw.items() if any(s in k for s in ("Accuracy", "GISStatus", "GeometrySource"))}
    return {"type": "Feature", "id": "doc:" + raw["FlocID"], "geometry": mapping(clipped),
            "properties": {"provider": "DOC", "assetId": raw["FlocID"], "globalId": raw["GlobalID"],
                           "name": raw.get("TechObjectName"), "kind": kind.lower(),
                           "characteristics": characteristics(raw), "quality": quality,
                           "rawProperties": raw, "clipped": not clipped.equals(original),
                           "routeComplete": False, "geometryRole": "independent-source-asset"}}


def main():
    for kind, item in ITEMS.items():
        base = f"https://services1.arcgis.com/3JjYDyG3oajxU6HO/arcgis/rest/services/DOC_{kind}_Open_Data/FeatureServer/0"
        meta = json_fetch(base + "?f=pjson", kind + "-layer.json")
        item_meta = json_fetch(f"https://www.arcgis.com/sharing/rest/content/items/{item}?f=pjson", kind + "-item.json")
        for label, value in (("layer",meta),("item",item_meta)):
            dump(DATA / f"provenance/doc-{kind.lower()}-{label}.json", value)
        selection = {"where": "1=1", "geometry": ",".join(map(str, BBOX)),
                     "geometryType": "esriGeometryEnvelope", "inSR": 4326,
                     "spatialRel": "esriSpatialRelIntersects"}
        def query(label, **kwargs):
            return json_fetch(base + "/query?" + urlencode({**selection, "f": "json", **kwargs}),
                              f"{kind}-{label}.json", 1024*1024)
        count = query("count", returnCountOnly="true")["count"]
        ids = sorted(query("ids", returnIdsOnly="true")["objectIds"] or [])
        if len(set(ids)) != count:
            raise ValueError("DOC ID/count mismatch")
        page_size = min(50, meta["maxRecordCount"])
        features, seen = [], []
        for offset in range(0, len(ids), page_size):
            page_ids = ids[offset:offset+page_size]
            page = query(f"page-{offset}", f="geojson", objectIds=",".join(map(str,page_ids)),
                         outFields="*", outSR=4326, returnGeometry="true",
                         orderByFields=meta["objectIdField"] + " ASC")
            if page.get("exceededTransferLimit") or page.get("properties", {}).get("exceededTransferLimit"):
                raise ValueError("DOC transfer limit exceeded")
            returned = [f["properties"][meta["objectIdField"]] for f in page["features"]]
            if sorted(returned) != page_ids:
                raise ValueError("DOC page incomplete")
            seen.extend(returned)
            features.extend(normalize(f, kind) for f in page["features"])
        after = query("ids-after", returnIdsOnly="true")
        meta_after = json_fetch(base + "?f=pjson", kind + "-layer-after.json")
        if sorted(after["objectIds"] or []) != ids or meta_after.get("editingInfo") != meta.get("editingInfo"):
            raise ValueError("DOC changed during snapshot; acquire a fresh snapshot")
        if sorted(seen) != ids or len({f['id'] for f in features}) != count:
            raise ValueError("DOC count or stable-identity collision")
        if len({f['properties']['globalId'] for f in features}) != count:
            raise ValueError("DOC GlobalID collision")
        collection = {"type": "FeatureCollection", "bbox": BBOX, "features": features}
        dump(DATA / f"work/doc-{kind.lower()}.geojson", collection)
        receipt = json.loads((DATA / f"raw/{kind}-ids.json.receipt.json").read_text())
        dump(DATA / f"provenance/doc-{kind.lower()}-snapshot.json", {
            "sourceUrl": base, "itemId": item, "acquiredAt": receipt['acquiredAt'],
            "sourceLastEditEpochMs": meta.get("editingInfo", {}).get("dataLastEditDate"),
            "selection": selection, "count": count, "objectIds": ids, "pageSize": page_size,
            "pages": (count+page_size-1)//page_size, "countAndIdsReconciled": True,
            "stableIdentity": "DOC + FlocID; GlobalID retained; collisions reject snapshot",
            "routeComplete": False, "photosDownloaded": False,
            "modification": "Clipped individually to bbox; characteristics grouped by name; raw properties retained."})
        print(kind, count, [(f['id'],f['properties']['name']) for f in features], flush=True)


if __name__ == "__main__":
    main()
