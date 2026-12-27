"""Names fit for a watch, and the stops along a line."""
import math
import re
import unicodedata
from dataclasses import dataclass

from shapely import STRtree
from shapely.geometry import LineString, Point

from watch_lines import Line
from watch_route import FINISH, MAX_STOPS, Stop

HUT, CAMPSITE, SADDLE, SHELTER = 0, 1, 3, 10
STAY_M, SADDLE_M, SAME_M, FINISH_M = 400, 150, 500, 200
OFF_M = 1500
AGAIN_M = 1000
_KIND_WORDS = {"hut", "huts", "bivvy", "biv", "bivouac", "lodge", "shelter", "campsite", "campsites", "camp", "campground",
               "great", "walk", "the", "site", "road", "old", "new", "historic"}


@dataclass(frozen=True)
class Spot:
    """A hut, campsite, shelter or saddle a line may pass."""
    kind: int
    id: int
    name: str
    at: tuple[float, float]


def plain(text: str) -> str:
    """The same words in characters a watch font has: no dashes but the hyphen, no curly quotes."""
    text = unicodedata.normalize("NFC", text).replace("’", "'").replace("‘", "'")
    text = re.sub(r"(?<=\d)\s*[–—−-]\s*(?=\d)", "-", text)
    return re.sub(r"\s+", " ", re.sub(r"[–—−]", "-", text)).strip(" ,;")


def tidy(name: str) -> str:
    """An asset register's name without its codes: "T3: Kawhatau Base Hut", "Leaning Lodge Hut (2023)"."""
    name = re.sub(r"^T\d:?\s+|\s*\([^)]*\)|\s+(?:\d{4}|\dPO)$|/Amenity Area$|\s+-\s+Hut \d+$", "", plain(name))
    return re.sub(r"\bSth\b", "South", name).strip()


_LOOSE_END = re.compile(r"(?:\s+(?:to|and|of|the|via|from|mt|mount|-))+$", re.I)


def _one_name(name: str) -> str:
    """Without the second of two names: "Franz Josef Glacier/Kā Roimata o Hine Hukatere Walk"."""
    first, second = (part.split() for part in name.split("/"))
    end = next((i for i, w in enumerate(second) if w.lower() in _KIND_WORDS | {"track", "route"}), len(second))
    named = all(w[0].isupper() or w in ("a", "o", "te", "ki", "ngā", "the", "of") for w in second[:end])
    return " ".join(first + second[end:]) if named else name


def shorten(name: str, limit: int) -> str:
    """Within `limit` bytes: without what is in brackets, then without a second name, then without the last words."""
    if len(name.encode()) > limit:
        name = re.sub(r"\s*\([^)]*\)", "", name)
    if len(name.encode()) > limit and name.count("/") == 1:
        name = _one_name(name)
    while len(name.encode()) > limit and " " in name:
        name = _LOOSE_END.sub("", name.rsplit(" ", 1)[0]).rstrip(" ,-:")
    return name


def fold(text: str) -> str:
    """Lower case, no macrons, so that "Tōtaranui" and "Totaranui" are the same name."""
    return "".join(c for c in unicodedata.normalize("NFD", text.lower()) if not unicodedata.combining(c))


def _place_words(name: str) -> set[str]:
    return set(re.findall(r"[a-z0-9]+", fold(name).replace("'", ""))) - _KIND_WORDS


def same_place(a: str, b: str, exactly: bool = False) -> bool:
    """Whether two names differ only in what they call the place: "Moturau Hut" and "Moturau Campsite". One may have
    words the other leaves out, unless `exactly`."""
    a, b = _place_words(a), _place_words(b)
    return bool(a and b) and (a == b or not exactly and (a <= b or b <= a))


def _told(text: str, places: list[tuple[str, float]]) -> int:
    """Pairs of places the text names in the order of the line, less those it names the other way; 0 if that is unclear."""
    text, seen = fold(text), {}
    for name, along in places:
        found = text.find(re.sub(r"( great walk)? (hut|campsite|bivvy|bivouac|shelter)$", "", fold(name)))
        if found >= 0:
            seen.setdefault(found, along)
    order = [along for _, along in sorted(seen.items())]
    pairs = [(b > a) - (b < a) for i, a in enumerate(order) for b in order[i + 1:] if abs(a - b) > SAME_M]
    return sum(pairs) if abs(sum(pairs)) * 2 >= len(pairs) else 0


def _passes(path: LineString, at: tuple[float, float], within: float) -> list[float]:
    """Where along the line it is nearest to `at`, for each time it comes within reach after AGAIN_M or more away."""
    spot, along, last, found = Point(at), 0.0, -math.inf, []
    for p, q in zip(path.coords, path.coords[1:]):
        step = LineString([p, q])
        off, here = step.distance(spot), along + step.project(spot)
        along += step.length
        if off > within:
            continue
        if here - last >= AGAIN_M:
            found.append((off, here))
        else:
            found[-1] = min(found[-1], (off, here))
        last = here
    return [here for _, here in found]


def _aside(spot: Spot, off: float, along: float) -> Stop:
    """A hut and how far off the line it is: "Angelus Hut, 650 m off"."""
    far = f", {off / 1000:.1f} km off" if off >= 950 else f", {round(off / 50) * 50} m off"
    return Stop(along, HUT, spot.id, shorten(spot.name, 30 - len(far)) + far)


class Spots:
    def __init__(self, spots: list[Spot]):
        self.spots = spots
        self.tree = STRtree([Point(s.at) for s in spots])

    def _along(self, path: LineString, within: float = STAY_M) -> list[tuple[Spot, float]]:
        near = [self.spots[i] for i in self.tree.query(path, predicate="dwithin", distance=within)]
        return [(s, path.project(Point(s.at))) for s in near if s.kind != SADDLE or path.distance(Point(s.at)) <= SADDLE_M]

    def told(self, line: Line, headings: str, text: str) -> int:
        """Whether DOC's words take the huts of a line from its first end (over 0) or its last (under 0), and how
        surely: 3 or more is three huts in order. DOC heads each day "This Hut to That Hut"."""
        def words(within: float) -> tuple[int, int]:
            places = [(s.name, along) for s, along in self._along(LineString(line.points), within) if s.kind != SADDLE]
            return _told(headings, places), _told(text, places)

        by_heading, by_text = words(STAY_M)
        if line.loop and not by_heading and not by_text:
            return words(OFF_M)[1]  # round a loop, a hut up a side track tells the way too
        return by_text if abs(by_heading) < 3 <= abs(by_text) and by_heading * by_text >= 0 else by_heading

    def _beside(self, path: LineString, text: str, kept: list[Spot]) -> list[Stop]:
        """Huts up a side track that DOC's words for the walk name, with how far off the line they are."""
        text, stops = fold(text), []
        for spot in (self.spots[i] for i in self.tree.query(path, predicate="dwithin", distance=OFF_M)):
            off, along = path.distance(Point(spot.at)), path.project(Point(spot.at))
            if spot.kind != HUT or off <= STAY_M or not SAME_M < along < path.length - SAME_M or fold(spot.name) not in text:
                continue
            if not any(same_place(spot.name, k.name) for k in kept):
                stops.append(_aside(spot, off, along))
        return stops

    def _finish(self, path: LineString, name: str) -> Stop:
        """The end of a line at no hut, though it may stop short of one the walk is named for."""
        for spot in (self.spots[i] for i in self.tree.query(path, predicate="dwithin", distance=OFF_M)):
            off, along = path.distance(Point(spot.at)), path.project(Point(spot.at))
            if spot.kind == HUT and off > STAY_M and along == path.length and fold(spot.name) in fold(name):
                return _aside(spot, off, along)
        return Stop(path.length, FINISH, 0, "Finish")

    def stops(self, line: Line, text: str = "", name: str = "") -> tuple[Stop, ...]:
        """In order along the line, with one for a hut and its campsite. A line that ends at a hut has it for
        its last stop; any other has a stop for its finish. `text` is what DOC says of the walk called `name`."""
        path = LineString(line.points)
        found = self._along(path)
        rank = {HUT: 0, CAMPSITE: 1, SHELTER: 2, SADDLE: 3}
        # Of two huts with one name the plain one is the one to stay in: "Julia Hut", not "Julia Hut (old)".
        found.sort(key=lambda f: (rank[f[0].kind], len(f[0].name) if f[0].kind == HUT else 0, f[1]))
        kept: list[tuple[Spot, float]] = []
        for spot, along in found:
            near = [k for k, at in kept if abs(at - along) < SAME_M or math.dist(k.at, spot.at) < SAME_M]
            twice = spot.kind == SADDLE and any(k.kind == SADDLE and math.dist(k.at, spot.at) < SADDLE_M for k in near)
            if not twice and not any(same_place(spot.name, k.name) for k in near):
                kept.append((spot, along))
        if line.loop:
            # Its tail is walked twice, and so are the huts on it passed.
            kept += [(spot, again) for spot, along in kept
                     for again in _passes(path, spot.at, SADDLE_M if spot.kind == SADDLE else STAY_M)
                     if AGAIN_M <= abs(again - along) <= path.length - AGAIN_M]
        kept = kept[:MAX_STOPS - 1]
        end = max((along for spot, along in kept if spot.kind != SADDLE), default=0.0)
        ends_at_stay = not line.loop and path.length - end <= min(FINISH_M, path.length / 2)
        stops = [Stop(along, spot.kind, spot.id, shorten(spot.name, 30)) for spot, along in sorted(kept, key=lambda f: f[1])
                 if not ends_at_stay or spot.kind != SADDLE or along < end]
        beside = self._beside(path, text, [spot for spot, _ in kept])
        stops = sorted(stops + beside[:MAX_STOPS - 1 - len(stops)], key=lambda s: s.along)
        return tuple(stops + [self._finish(path, name)] * (not ends_at_stay))
