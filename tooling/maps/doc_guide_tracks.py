"""Walks for the DOC guide: DOC's walking experiences layer joined to its tracks API.

A walk is keyed by its DOC page GUID (`doc-walk:<guid>`), which is also the track's asset ID without dashes.
The API gives the track's line (NZTM) and structured facts; the page gives the text and photos; the ArcGIS
layer gives the pin DOC shows and the walks the API lacks.
"""
import ast
import json
import math

import doc_guide_fetch as fetch
import doc_guide_parse as pages


def literal(value):
    """Some detail fields arrive as Python reprs ("['Easiest']", "None"); this is the value they spell."""
    if not isinstance(value, str):
        return value
    text = value.strip()
    if text in ("", "None", "null", "[]"):
        return None
    if text in ("True", "False"):
        return text == "True"
    if text[0] in "[(" and text[-1] in "])":
        try:
            parsed = ast.literal_eval(text)
        except (ValueError, SyntaxError):
            return value
        return list(parsed) if isinstance(parsed, (list, tuple)) else parsed
    return value


def words(value):
    """A detail field as clean text, or None."""
    value = literal(value)
    return pages.clean(value) or None if isinstance(value, str) else None


def word_list(value):
    """A detail field as a list of clean, non-empty strings (a lone string becomes a one-item list)."""
    value = literal(value)
    items = [value] if isinstance(value, str) else value if isinstance(value, list) else []
    out = [pages.clean(x) for x in items if isinstance(x, str) and pages.clean(x)]
    return out or None


def wgs84_parts(parts):
    """NZTM line parts -> WGS84 parts (6 decimals, about 0.1 m), without repeated points or parts too short to
    draw. A part is a list of [x, y]; anything malformed is dropped."""
    from rasterio.warp import transform
    parts = [[p for p in part if isinstance(p, list) and len(p) >= 2
              and all(isinstance(c, (int, float)) for c in p[:2])] for part in parts if isinstance(part, list)]
    flat = [p for part in parts for p in part]
    if not flat:
        return []
    lon, lat = transform("EPSG:2193", "EPSG:4326", [p[0] for p in flat], [p[1] for p in flat])
    points, out, n = list(zip((round(x, 6) for x in lon), (round(y, 6) for y in lat))), [], 0
    for part in parts:
        line = []
        for x, y in points[n:n + len(part)]:
            if not line or line[-1] != [x, y]:
                line.append([x, y])
        n += len(part)
        if len(line) >= 2:
            out.append(line)
    return out


def line_parts(*candidates):
    """The first candidate that is a non-empty list of parts, as DOC gives `line`: [[[x, y], ...], ...]."""
    for line in candidates:
        line = literal(line)
        if isinstance(line, list) and line and all(isinstance(part, list) for part in line):
            return line
    return None


def facts(detail):
    """The structured facts a walk carries from its API detail record. Keys match the hut and campsite
    files where the meaning is the same (`place`, `dogs`, `activities`, `intro`)."""
    category = word_list(detail.get("walkTrackCategory"))
    mtb = {"time": words(detail.get("mtbDuration")),
           "durationCategory": word_list(detail.get("mtbDurationCategory")),
           "difficulty": ", ".join(word_list(detail.get("mtbTrackCategory")) or []) or None}
    place = word_list(detail.get("locationArray"))
    return {
        "assetId": detail["assetId"], "name": words(detail.get("name")), "regions": word_list(detail.get("region")),
        "place": ", ".join(place) if place else None, "intro": words(detail.get("introduction")),
        "activities": word_list(detail.get("permittedActivities")), "distance": words(detail.get("distance")),
        "time": words(detail.get("walkDuration")), "durationCategory": word_list(detail.get("walkDurationCategory")),
        # Joined as the ArcGIS layer joins it ("Advanced, Expert"), so `difficulty` keeps one form.
        "difficulty": ", ".join(category) if category else None,
        # DOC marks tracks suitable for wheelchairs and buggies with `true`; anything else is no claim.
        "wheelchairs": literal(detail.get("wheelchairsAndBuggies")) is True or None,
        "dogs": words(detail.get("dogsAllowed")),
        "mtb": {k: v for k, v in mtb.items() if v} or None, "kayakingTime": words(detail.get("kayakingDuration")),
    }


# DOC's page phrase for each track category, and its mountain bike grades by the API's category words.
CATEGORY_LINE = {"Easiest": "Easy short walk", "Easy": "Easy to intermediate walking track",
                 "Intermediate": "Intermediate tramping track", "Advanced": "Advanced tramping track",
                 "Expert": "Expert route"}
WHEELCHAIR_LINE = "Wheelchair accessible short walk"  # DOC's phrase for an Easiest track open to wheelchairs
MTB_GRADE = {"Easiest": 1, "Easy": 2, "Intermediate": 3, "Advanced": 4, "Expert": 5, "Extreme": 6}


def _agrees(label, line, f):
    """Whether a page detail line says exactly what one of the API's facts says."""
    if label == "Walking and tramping":
        # Several categories print as one line: "Advanced tramping track Expert route".
        phrases = " ".join(WHEELCHAIR_LINE if c == "Easiest" and f.get("wheelchairs") else CATEGORY_LINE.get(c, "?")
                           for c in (f.get("difficulty") or "?").split(", "))
        return line in (f.get("time"), phrases)
    if label == "Dog access":
        return line == f.get("dogs")
    if label == "Mountain biking":
        mtb = f.get("mtb") or {}
        grades = " ".join(f"Grade {MTB_GRADE.get(c)}" for c in (mtb.get("difficulty") or "?").split(", "))
        return line in (mtb.get("time"), grades)
    return label == "Distance" and line == f.get("distance")


def count_repeats(details, f, stats):
    """Counts the page detail lines that say what an API fact says. They are kept: clients built before the
    API facts read them, and newer clients skip them in favour of the facts."""
    for d in details or []:
        same = sum(1 for line in d["lines"] if _agrees(d["label"], line, f))
        stats["repeatApi"] += same
        stats["other"] += len(d["lines"]) - same


def far(point, parts, metres=2000):
    """Whether a walk's pin is further than `metres` from every vertex of its line (equirectangular, which is
    close enough at these distances)."""
    lon0, lat0 = point
    k = math.cos(math.radians(lat0))
    near = min(((lon - lon0) * k) ** 2 + (lat - lat0) ** 2 for part in parts for lon, lat in part)
    return math.sqrt(near) * 111_320 > metres


def tracks(h):
    """{page guid: (list row, detail or None)} for every track the API lists."""
    if "api/tracks" not in h.done:
        return {}
    out = {}
    for row in fetch.tracks_listed(h):
        name = f"api/tracks/{row['assetId']}"
        detail = json.loads(h.read(name)) if h.done.get(name, {}).get("status") == 200 else None
        out[row["assetId"].replace("-", "")] = (row, detail)
    return out


def arcgis_rows(h):
    rows = []
    for name in sorted((n for n in h.done if n.startswith("arcgis/walks-page-")), key=lambda n: (len(n), n)):
        rows += json.loads(h.read(name))["features"]
    return sorted(rows, key=lambda f: f["properties"]["OBJECTID"])


def walk_features(h, parsed, page_fields, wgs84, compact):
    """Every walk: the ArcGIS layer's (one per page) joined to the API's tracks, then the API's tracks the layer
    lacks. `page_fields(page, url)` gives a page's details, sections and photos."""
    rows, api = arcgis_rows(h), tracks(h)
    counts = {"listed": len(rows), "page": 0, "duplicates": 0, "unlinked": 0, "tracks": len(api), "joined": 0,
              "apiOnly": 0, "apiLine": 0, "noDetail": sum(1 for _, d in api.values() if not d), "noGeometry": 0,
              "otherPage": 0, "markerOver2kmFromLine": []}
    repeats = {"repeatApi": 0, "other": 0}
    layer = {}
    for f in rows:
        guid = fetch.page_guid(f["properties"].get("walkingAndTrampingWebPage"))
        if not guid or not f.get("geometry"):
            counts["unlinked"] += 1
        elif guid in layer:
            counts["duplicates"] += 1
        else:
            layer[guid] = f
    features = []
    for guid in sorted(set(layer) | {g for g, (_, d) in api.items() if d}):
        row, detail = api.get(guid, (None, None))
        f = facts(detail) if detail else {}
        raw = layer[guid]["properties"] if guid in layer else {}
        link = raw.get("walkingAndTrampingWebPage") or (detail or {}).get("staticLink") or ""
        page, url = parsed.get(link)
        counts["otherPage"] += fetch.page_guid(link) not in (None, guid)
        counts["page"] += bool(page)
        if detail:
            counts["joined" if raw else "apiOnly"] += 1
        parts = wgs84_parts(line_parts((detail or {}).get("line"), (row or {}).get("line")) or [])
        xy = [(detail or {}).get("x"), (detail or {}).get("y")]
        api_point = wgs84(*xy) if all(isinstance(c, (int, float)) for c in xy) else None
        marker = layer[guid]["geometry"]["coordinates"] if guid in layer else api_point
        if parts and marker and far(marker, parts):
            counts["markerOver2kmFromLine"].append(guid)
        if parts:
            counts["apiLine"] += 1
            geometry = {"type": "MultiLineString", "coordinates": parts}
        elif marker:
            geometry = {"type": "Point", "coordinates": marker}
        else:
            counts["noGeometry"] += 1
            continue
        fields = page_fields(page, url)
        if f:
            count_repeats(fields.get("details"), f, repeats)
        layer_difficulty = words(raw.get("difficulty"))
        props = compact({
            "kind": "walk", "assetId": f.get("assetId"),
            "name": pages.clean(raw.get("name") or "") or f.get("name"),
            "regions": f.get("regions"), "place": f.get("place"),
            "difficulty": f.get("difficulty") or layer_difficulty, "time": f.get("time") or raw.get("completionTime"),
            "distance": f.get("distance"), "durationCategory": f.get("durationCategory"),
            "activities": f.get("activities"), "dogs": f.get("dogs"), "wheelchairs": f.get("wheelchairs"),
            "mtb": f.get("mtb"), "kayakingTime": f.get("kayakingTime"), "marker": marker,
            "intro": (page or {}).get("intro") or f.get("intro") or pages.clean(raw.get("introduction") or ""),
            "url": url or link.strip() or None, **compact(fields)})
        if not props.get("name"):
            counts["noName"] = counts.get("noName", 0) + 1
            continue
        features.append({"type": "Feature", "id": f"doc-walk:{guid}", "geometry": geometry, "properties": props})
    counts["detailLines"] = repeats
    return features, counts
