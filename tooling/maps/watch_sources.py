"""What the watch's places are made from, all local, in NZTM."""
import json
import os
import re
import sqlite3
from dataclasses import dataclass
from itertools import accumulate, pairwise
from pathlib import Path

import shapely
from rasterio.warp import transform
from shapely.geometry import LineString

from watch_lines import Stated

ROOT = Path(__file__).resolve().parents[2]
SHARE = Path.home() / ".local/share/bushline"
STORE = Path(os.environ.get("BUSHLINE_DATA_DIR") or SHARE / "tiles")
DOT_M = 2.0
WALKED = "Walking and tramping"
TOPO50 = SHARE / "sources/topo-vector/work/topographic-data/topographic-data.gpkg"


@dataclass(frozen=True)
class Named:
    id: str
    name: str
    at: tuple[float, float]
    source: dict


def nztm(lonlat, crs="EPSG:4326") -> list[tuple[float, float]]:
    return list(zip(*transform(crs, "EPSG:2193", [p[0] for p in lonlat], [p[1] for p in lonlat]))) if lonlat else []


def _latest(folder: Path) -> Path:
    return max(p for p in folder.iterdir() if re.fullmatch(r"\d{4}-\d\d-\d\d", p.name))


def _features(path: Path) -> list[dict]:
    return json.loads(path.read_bytes())["features"]


def _points(features) -> list[Named]:
    places = nztm([f["geometry"]["coordinates"][:2] for f in features])
    return [Named(f["id"], f["properties"]["name"], at, f["properties"]) for f, at in zip(features, places)]


def guide() -> tuple[str, Path]:
    folder = _latest(SHARE / "sources/doc-guide/out")
    return folder.name, folder


def guide_points(folder: Path, kind: str) -> list[Named]:
    return _points(_features(folder / f"guide-{kind}.geojson"))


def guide_walks(folder: Path) -> list[tuple[Named, list]]:
    """Each walk at DOC's marker, which is mid way along it, and the parts of its line that are more than a dot."""
    walks = _features(folder / "guide-walks.geojson")
    markers = nztm([f["properties"]["marker"] for f in walks])
    return [(Named(f["id"], f["properties"]["name"], at, f["properties"]),
             [part for part in map(nztm, f["geometry"]["coordinates"]) if len(part) > 1 and LineString(part).length > DOT_M]
             if f["geometry"]["type"] == "MultiLineString" and WALKED in (f["properties"].get("activities") or [WALKED]) else [])
            for f, at in zip(walks, markers)]


def open_data(kind: str) -> list[Named]:
    """DOC's open data. It keeps closed, demolished and never opened assets: see `in_use`."""
    return _points(_features(_latest(ROOT / "data/doc-national/out") / f"doc-{kind}.geojson"))


def in_use(place: Named) -> bool:
    facts = place.source["characteristics"]
    return facts.get("USER_STATUS") == ["OPEN"] and facts.get("PUBLIC_USE") == ["Yes"]


def gazetteer() -> list[Named]:
    return _points([f for f in _features(_latest(ROOT / "data/gazetteer/out") / "places.geojson")
                    if f["geometry"]["coordinates"][0] > 165])


def _distance_lines(walk: dict) -> str:
    return " | ".join(line for d in walk.get("details", []) if d["label"] == "Distance" for line in d["lines"])


def stated(walk: dict) -> Stated:
    """A single distance with its form. DOC writes the form after the distance on the page, not in the field."""
    lines, field = _distance_lines(walk), (walk.get("distance") or "").lower()
    words = f"{lines} {walk['name']} {walk.get('time') or ''}".lower()
    form = next((f for f in ("one way", "return", "loop") if f in field), None)
    if form == "return" and "loop" in words:
        form = "loop"
    form = form or next((f for f in ("loop", "circuit", "return", "one way") if f in words), "")
    found = re.findall(r"(\d+(?:\.\d+)?)\s*(km|m)\b", lines)
    single = len(found) == 1 and not re.search(r"\d\s*(?:-|–|to)\s*\d", lines)
    metres = float(found[0][0]) * (1000 if found[0][1] == "km" else 1) if single else None
    return Stated(metres, "loop" if form == "circuit" else form, bool(re.search(r"(walks|tracks)$", walk["name"])))


def distance_words(walk: dict) -> str:
    """DOC's distance and whether it is there and back: "23 km return"."""
    field, lines = walk.get("distance") or "", _distance_lines(walk)
    forms = ("loop", "return", "one way")
    form = next((f for f in forms if f in lines), None)
    return f"{field.rstrip(' ,')} {form}" if field and form and not any(f in field for f in forms) else field


def described(walk: dict) -> tuple[str, str]:
    """The headings of DOC's description, and all of its words. Its introduction names the far hut first."""
    blocks = [b for s in walk.get("sections", []) if s["title"] == "Description" for b in s["blocks"]]
    return " ".join(b[1] for b in blocks if b[0] == "h"), " ".join(b[1] for b in blocks)


class Topo50:
    def __init__(self, path: Path = TOPO50):
        self.db = sqlite3.connect(f"file:{path}?mode=ro&immutable=1", uri=True)

    @staticmethod
    def _shape(blob: bytes):
        return shapely.from_wkb(blob[8 + (0, 32, 48, 48, 64)[blob[3] >> 1 & 7]:])

    def lines(self, kind: str, points, margin=0.03) -> list:
        """Lines of the roads ("road") or tracks ("track") round some NZTM positions."""
        east, north = zip(*points)
        lon, lat = transform("EPSG:2193", "EPSG:4167", [min(east), min(east), max(east), max(east)],
                             [min(north), max(north), min(north), max(north)])
        box = min(lon) - margin, max(lon) + margin, min(lat) - margin, max(lat) + margin
        rows = self.db.execute(f"SELECT r.geometry FROM {kind}_line r JOIN rtree_{kind}_line_geometry i ON r.auto_int_pk = i.id "
                               "WHERE i.maxx > ? AND i.minx < ? AND i.maxy > ? AND i.miny < ?", box)
        shapes = [self._shape(g) for g, in rows]
        # All at once: to set up a transformation takes longer than the points of a line.
        points = nztm([p for shape in shapes for p in shape.coords], "EPSG:4167")
        ends = list(accumulate(len(shape.coords) for shape in shapes))
        return [points[a:b] for a, b in pairwise([0, *ends])]

    def shelter(self) -> list[Named]:
        """Huts, bivouacs and shelters of the mainland and Stewart Island. `built` is false for a name alone, which
        LINZ sets beside its building."""
        rows = self.db.execute("""
            SELECT t50_fid, name, geometry, subtype, status, 1 FROM building_point WHERE subtype IN ('hut', 'shelter')
            UNION ALL SELECT t50_fid, name, geometry, CASE subtype WHEN 'rock' THEN 'shelter' ELSE 'hut' END, status, 1
                FROM structure_point WHERE type = 'bivouac'
            UNION ALL SELECT t50_fid, name, geometry, CASE desc_code WHEN 'HUT' THEN 'hut' ELSE 'shelter' END, NULL, 0
                FROM geographic_name WHERE desc_code = 'HUT' OR (desc_code = 'BLDG' AND name LIKE '% Shelter')
            """).fetchall()
        rows = [(row, self._shape(row[2]).coords[0]) for row in rows]
        rows = [r for r in rows if r[1][0] > 165 and r[1][1] > -47.6]
        return [Named(f"linz:{fid}", name or "", at, {"kind": kind, "status": status, "built": bool(built)})
                for ((fid, name, _, kind, status, built), _), at in zip(rows, nztm([at for _, at in rows], "EPSG:4167"))]
