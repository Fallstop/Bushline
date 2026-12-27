"""Builds the watch's places.json and its walks file: pebble/docs/formats.md, "places.json" and "Route".

Every DOC hut, campsite and guide walk, and the huts and shelters only LINZ has. Run with a directory to write to."""
import argparse
import functools
import hashlib
import json
import math
import re
import statistics
import zlib
from collections import Counter
from dataclasses import dataclass
from multiprocessing import Pool
from pathlib import Path

import numpy as np
from shapely.geometry import LineString

import watch_elevation
import watch_sources as sources
from watch_lines import Line, join, over_tracks, to_a_road
from watch_route import HEIGHTS, NO_TRACK, Mark, Route, encode_simplified, nearest
from watch_sources import Named
from watch_stops import CAMPSITE, HUT, SADDLE, SAME_M, SHELTER, Spot, Spots, plain, same_place, shorten, tidy
from watch_water import rivers, tides

BOOKABLE, CLOSED, NOT_DOC = 1, 2, 4
NO_DOGS, DOGS_IF = 1, 4
STEP_M = 25.0
HYSTERESIS_M = 4.0
LONGEST_HOLE_M = 500.0
BEACH_M = 10.0
FROM_DOC_HUT_M = 300.0
MOVED_M = 2000.0
ONE_BUILDING_M = 30.0


@dataclass(frozen=True)
class Stay:
    feature: str
    kind: int
    at: tuple[float, float]
    name: str
    category: str = ""
    sleeps: int = -1
    flags: int = 0
    facilities: tuple[str, ...] = ()

    @property
    def id(self) -> int:
        return place_id(self.feature)


def place_id(feature: str) -> int:
    return zlib.crc32(feature.encode())


def _doc_stay(place: Named, kind: int) -> Stay:
    p = place.source
    sleeps = p.get("bunks") if kind == HUT else (p.get("poweredSites") or 0) + (p.get("unpoweredSites") or 0)
    return Stay(place.id, kind, place.at, plain(place.name), p["category"], sleeps or -1,
                BOOKABLE * bool(p["bookable"]) | CLOSED * (p["status"] != "OPEN"), tuple(p.get("facilities", ())))


def _register_stay(place: Named, kind: int) -> Stay:
    facts = place.source["characteristics"]
    count = lambda key: int(re.match(r"\d*", (facts.get(key) or [None])[0] or "")[0] or 0)
    sleeps = count("WEB_HUT_BUNKS") if kind == HUT else count("WEB_NUM_SITES_POWER") + count("WEB_NUM_SITES_NON_POWER")
    category = re.sub(r" Hut$", "", place.source["rawProperties"]["SubObjectType"] or "").replace("-", " ")
    return Stay(place.id, kind, place.at, tidy(place.name), category.replace("Basic/Bivvy", "Basic/bivvies"), sleeps or -1)


def _near(stays: list[Stay], at, distance: float) -> list[Stay]:
    return [s for s in stays if math.dist(s.at, at) < distance]


def doc_stays(folder: Path) -> tuple[list[Stay], list[Stay]]:
    """The guide has the better names, so DOC's open data adds only what the guide lacks. Also what is closed or gone."""
    kinds = (HUT, "huts"), (CAMPSITE, "campsites")
    stays = [_doc_stay(p, kind) for kind, name in kinds for p in sources.guide_points(folder, name)]
    known, gone = {s.feature for s in stays}, []
    for kind, name in kinds:
        for place in sources.open_data(name):
            stay = _register_stay(place, kind)
            beside = [s for s in _near(stays, stay.at, SAME_M) if s.kind == kind]
            if stay.feature in known or any(same_place(s.name, stay.name) for s in beside):
                continue
            (stays if sources.in_use(place) else gone).append(stay)
    return stays, gone


def linz_stays(found: list[Named], doc: list[Stay]) -> list[Stay]:
    """Named huts and shelters away from DOC's. A name on the map without its building takes the nearest one's place."""
    nameless = [p for p in found if not p.name and p.source["built"]]
    huts = [s for s in doc if s.kind == HUT]
    stays: list[Stay] = []
    for place in sorted((p for p in found if p.name), key=lambda p: (not p.source["built"], p.id)):
        name, status, at = plain(place.name), place.source["status"], place.at
        if status == "derelict":
            continue
        if not place.source["built"]:
            at = min((p.at for p in nameless), key=lambda a: math.dist(a, at), default=at)
            at = at if math.dist(at, place.at) < FROM_DOC_HUT_M else place.at
        if (_near(huts, at, FROM_DOC_HUT_M) or _near(stays, at, ONE_BUILDING_M) or any(
                same_place(s.name, name) for s in _near(doc + stays, at, SAME_M))
                or any(same_place(s.name, name, exactly=True) for s in _near(huts, at, MOVED_M))):
            continue
        kind = SHELTER if place.source["kind"] == "shelter" else HUT
        category = status.capitalize() if status in ("private", "historic") else ""
        stays.append(Stay(place.id, kind, at, name, category, flags=NOT_DOC | CLOSED * (status == "closed")))
    return stays


@functools.lru_cache(1)
def _topo50() -> sources.Topo50:
    return sources.Topo50()


def _join(walk) -> Line | None:
    place, parts = walk
    if not parts:
        return None
    drawn = [p for part in parts for p in part]
    roads, tracks, stated = _topo50().lines("road", drawn), _topo50().lines("track", drawn), sources.stated(place.source)
    line = join(parts, roads, stated, place.at)
    return to_a_road(over_tracks(line, roads + tracks) if line.gaps else line, tracks, roads, stated)


def along(line: Line) -> np.ndarray:
    """Metres to each height sample: every STEP_M or a little less, both ends included."""
    length = LineString(line.points).length
    return np.linspace(0, length, math.ceil(length / STEP_M) + 1)


def at_metres(line: Line, metres: np.ndarray) -> np.ndarray:
    points = np.asarray(line.points)
    seen = np.concatenate([[0], np.cumsum(np.hypot(*np.diff(points, axis=0).T))])
    return np.column_stack([np.interp(metres, seen, points[:, 0]), np.interp(metres, seen, points[:, 1])])


def without_holes(metres: np.ndarray, heights: np.ndarray) -> np.ndarray | None:
    """Holes filled in a straight line; None where a long one leaves the profile a guess. The survey stops short of
    the sea, so a long hole with a beach at both ends is beach."""
    known = np.isfinite(heights)
    if not known.any():
        return None
    filled = np.interp(metres, metres[known], heights[known])
    at = np.concatenate([[0], metres[known], metres[-1:]])
    beach = np.interp(at, metres, filled) < BEACH_M
    if (np.diff(at)[~(beach[1:] & beach[:-1])] > LONGEST_HOLE_M).any():
        return None
    return filled


def even(heights: np.ndarray) -> np.ndarray:
    """Each the mean of five, as lines.ts: on a steep side the ground a few metres off the track goes up and down
    where the track does not."""
    last = len(heights) - 1
    return np.array([heights[i - r:i + r + 1].mean() for i in range(last + 1) for r in [min(2, i, last - i)]])


def climb(heights) -> tuple[float, float]:
    """Up and down, counting only changes over HYSTERESIS_M, as ElevationProfile.summary does."""
    up = down = 0.0
    counted = heights[0]
    for h in heights:
        if abs(h - counted) > HYSTERESIS_M:
            up, down, counted = up + max(h - counted, 0), down + max(counted - h, 0), h
    return float(up), float(down)


def walking_minutes(metres: float, up: float, down: float) -> float:
    """DIN 33466, as WalkingTime.kt."""
    flat, vertical = metres / 4000, up / 300 + down / 500
    return 60 * (max(flat, vertical) + min(flat, vertical) / 2)


def route(name: str, line: Line, heights: np.ndarray | None, spots: Spots, text: str = "") -> Route:
    metres = along(line)
    up, down = climb(even(heights)) if heights is not None else (0.0, 0.0)
    stored = () if heights is None else tuple(np.interp(np.linspace(0, metres[-1], HEIGHTS), metres, heights))
    return Route(shorten(plain(name), 40), line.points, metres[-1], up, down, walking_minutes(metres[-1], up, down),
                 line.loop, stored, spots.stops(line, text, name), tuple(Mark(a, b, NO_TRACK) for a, b in line.gaps))


def _facing(line: Line, heights: np.ndarray, told: int) -> tuple[Line, np.ndarray]:
    """From the end DOC describes first; failing that the one by the road. Between two roads people walk down, as on
    the Tongariro Alpine Crossing; away from roads they set out from the valley."""
    if abs(told) >= 3 or (told and line.start != "known"):
        turn = told < 0
    elif line.start == "known" or line.loop:
        turn = False
    else:
        turn = (heights[0] < heights[-1]) == (line.start == "either road")
    return (line.reversed(), heights[::-1]) if turn else (line, heights)


def walk_row(place: Named, line: Line | None, offset: int, blob: bytes) -> list:
    p = place.source
    dogs = p.get("dogs") or ""
    flags = NO_DOGS * dogs.startswith("No dogs") | DOGS_IF * ("leash" in dogs or "permit" in dogs)
    at = line.points[0] if line else place.at
    end = line.points[-1] if line and not line.loop else (0, 0)
    return [place_id(place.id), nearest(at[0]), nearest(at[1]), plain(place.name), plain((p.get("time") or "").replace(" |", ",")),
            plain(sources.distance_words(p).replace(" |", ",")), p.get("difficulty") or "", flags, offset, len(blob),
            nearest(LineString(line.points).length) if line else 0, rivers(p), tides(p), nearest(end[0]), nearest(end[1])]


def build(out: Path, workers: int) -> dict:
    date, folder = sources.guide()
    stays, gone = doc_stays(folder)
    stays += linz_stays(_topo50().shelter(), stays + gone)
    walks = sources.guide_walks(folder)
    with Pool(workers) as pool:
        lines = pool.map(_join, walks, chunksize=4)

    samples = [at_metres(line, along(line)) for line in lines if line]
    places = np.concatenate([np.array([s.at for s in stays]), *samples])
    heights = watch_elevation.heights(sources.STORE, places[:, 0], places[:, 1], workers)
    stay_heights, *walk_heights = np.split(heights, np.cumsum([len(stays)] + [len(s) for s in samples])[:-1])

    names = Counter(f for s in stays for f in s.facilities)
    facilities = [f for f, _ in sorted(names.items(), key=lambda f: (-f[1], f[0]))]
    if len(facilities) > 31:
        raise ValueError("too many facilities for a mask a script can hold")
    rows = [[s.id, s.kind, nearest(s.at[0]), nearest(s.at[1]), max(nearest(h), 0) if np.isfinite(h) else -1, s.name, s.category,
             s.sleeps, s.flags, sum(1 << facilities.index(f) for f in set(s.facilities))]
            for s, h in zip(stays, stay_heights)]

    saddles = [Spot(SADDLE, 0, plain(p.name), p.at) for p in sources.gazetteer() if p.source["type"] == "Pass"]
    spots = Spots([Spot(s.kind, s.id, s.name, s.at) for s in stays] + saddles)
    ready, profiles = [], iter(walk_heights)
    for (place, _), line in zip(walks, lines):
        if line:
            words = sources.described(place.source)
            line, profile = _facing(line, next(profiles), spots.told(line, *words))
            blob, _ = encode_simplified(route(place.name, line, without_holes(along(line), profile), spots, words[1]))
            ready.append((place, line, blob))
        else:
            ready.append((place, None, b""))
    walk_rows, offset = [], 0
    ready.sort(key=lambda r: (r[1].points[0] if r[1] else r[0].at)[0])
    for place, line, blob in ready:
        walk_rows.append(walk_row(place, line, offset if blob else 0, blob))
        offset += len(blob)
    ids = [r[0] for r in rows + walk_rows]
    if len(set(ids)) != len(ids):
        raise ValueError("two places have one id")

    walks_file = b"".join(blob for _, _, blob in ready)
    digest = hashlib.sha256(walks_file).hexdigest()
    name = f"nz-watch-walks-{date.replace('-', '')}-{digest[:12]}.tpk"
    (out / name).write_bytes(walks_file)
    result = {"date": date, "facilities": facilities, "stays": sorted(rows, key=lambda r: r[2]), "walks": walk_rows,
              "walksFile": name}
    (out / "places.json").write_text(json.dumps(result, ensure_ascii=False, separators=(",", ":")))
    sizes = [len(blob) for _, _, blob in ready if blob]
    kinds = Counter((s.kind, bool(s.flags & NOT_DOC)) for s in stays)
    return {"walksFile": {"url": f"/topo/{name}", "bytes": len(walks_file), "sha256": digest},
            "huts": kinds[HUT, False], "campsites": kinds[CAMPSITE, False], "linzHuts": kinds[HUT, True],
            "linzShelters": kinds[SHELTER, True], "walks": len(walks), "walksWithLine": len(sizes),
            "walksWithGaps": sum(bool(line and line.gaps) for line in lines), "loops": sum(bool(line and line.loop) for line in lines),
            "placesBytes": (out / "places.json").stat().st_size,
            "medianBlob": round(statistics.median(sizes)), "largestBlob": max(sizes)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("--workers", type=int, default=8)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    print(json.dumps(build(args.out, args.workers), indent=1))


if __name__ == "__main__":
    main()
