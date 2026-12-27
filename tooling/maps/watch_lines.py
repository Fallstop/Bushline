"""One line a person would walk, from the loose parts of a DOC walk.

DOC draws a walk as parts in any order and direction, often with side tracks, loops and holes. The parts become
a network; every way through it from an end is a candidate; DOC's stated distance and the roads pick one."""
import math
from dataclasses import dataclass, field
from itertools import chain

from shapely import STRtree
from shapely.geometry import LineString, Point
from shapely.ops import nearest_points, substring, unary_union

from watch_network import TOUCH_M, Network, Parts, Way, key, with_vertex

ROAD_M = 200.0
OFF_ROAD_M = 1000.0
GAP_SHARE = 0.35
MAX_STEPS = 20_000


@dataclass(frozen=True)
class Stated:
    """What DOC says of a walk's length. `form` is "one way", "return", "loop" or ""."""
    metres: float | None = None
    form: str = ""
    several: bool = False
    """The parts are separate walks under one name, so a hole between them is not on anyone's way."""


@dataclass(frozen=True)
class Line:
    points: list
    gaps: list = field(default_factory=list)
    loop: bool = False
    start: str = "known"
    """"known" if the first point is where one sets out, "either road" if both ends will do, or "unknown"."""

    def reversed(self) -> "Line":
        total = LineString(self.points).length
        return Line(self.points[::-1], [(total - b, total - a) for a, b in reversed(self.gaps)], self.loop, self.start)


def _gaps_fit(way: Way) -> bool:
    """A gap is worth crossing only for a good deal more track on both sides of it."""
    if way.turn is not None:
        return way.gaps < GAP_SHARE / 2 * way.track
    done = 0.0
    for edge in way.edges:
        if not edge.gap:
            done += edge.metres
        elif edge.metres > GAP_SHARE * min(done, way.track - done):
            return False
    return True


def _miss(way: Way, stated: Stated) -> float:
    """How far the way is from DOC's distance, as the log of their ratio."""
    if way.loop or (way.turn is not None and stated.form != "one way"):
        twice = abs(math.log((way.track + way.gaps + way.tail) / stated.metres))
        return twice if stated.form else min(twice, abs(math.log((way.track + way.gaps) / stated.metres)))
    once = math.log((way.track + way.gaps) / stated.metres)
    if stated.form == "return":
        return abs(once + math.log(2))
    return abs(once) if stated.form else min(abs(once), abs(once + math.log(2)) + 0.1)


def _detour(way: Way, shortest: dict) -> tuple[tuple, float]:
    """Where the way ends, and how many times longer it is than it need be: to its end, or to the far side of a loop."""
    node, along = way.start, 0.0
    far, short = 0.0, 1.0
    for edge in way.edges:
        node, along = edge.other(node), along + edge.metres
        round_loop = min(along - way.tail, way.tail + way.circuit - along)
        if way.turn is not None and round_loop > far:
            far, short = round_loop, max(1.0, shortest[node][0] - way.tail)
    if way.turn is not None:
        return way.start, max(1.0, far / short)
    return node, along / shortest[node][0]


def _choose(network: Network, starts: list, at_road: set, stated: Stated, marker) -> Way | None:
    """The longest way, by a score in logs of length: each thing in a way's favour is worth so much more of it.
    DOC's distance, where there is one, counts for most, and then a road at an end; the marker is on the part of a
    network that DOC means."""
    ends = set(network.ends())
    marked = {e for edges in network.at.values() for e in edges
              if marker and LineString(e.points).distance(Point(marker)) < TOUCH_M}
    best, best_score = None, -math.inf
    for start in starts:
        shortest = network.shortest(start)
        for way in chain(network.plain_ways(start, ends, shortest), network.ways(start, ends, MAX_STEPS // len(starts))):
            if not way.track or not _gaps_fit(way):
                continue
            finish, detour = _detour(way, shortest)
            score = math.log(way.track) - 3 * way.gaps / way.track
            score += 0.8 * bool(at_road & {way.start, finish}) + 0.1 * (at_road >= {way.start, finish})
            score += 0.6 * (not marked.isdisjoint(way.edges))
            if stated.form:
                score += 0.6 * (way.loop == (stated.form == "loop"))
            # A small loop at the end of a long line is most often a side walk.
            score -= 0.5 * (stated.form == "one way" and way.turn is not None)
            if stated.metres:
                score -= 4 * max(0.0, _miss(way, stated) - 0.05) + 0.3 * math.log(detour)
            else:
                score -= 3 * math.log(detour)
            if score > best_score:
                best, best_score = way, score
    return best


def _trace(way: Way) -> tuple[list, list]:
    points, gaps, node, along = [way.edges[0].leaving(way.start)[0]], [], way.start, 0.0
    edges = way.edges
    if way.loop:
        edges += way.edges[:way.turn][::-1]
    for edge in edges:
        points += edge.leaving(node)[1:]
        if edge.gap:
            gaps.append((along, along + edge.metres))
        along += edge.metres
        node = edge.other(node)
    return points, gaps


def _by_track(a, b, ways: list) -> list | None:
    """The map's own way from `a` to `b`, if it has one that is not much longer than the straight line."""
    most = 2 * math.dist(a, b)
    tied, cuts = Parts([w for w in ways if LineString(w).distance(LineString([a, b])) < most]), []
    for end in (a, b):
        away, i = min(((LineString(p).distance(Point(end)), i) for i, p in enumerate(tied.parts)), default=(math.inf, 0))
        if away > TOUCH_M:
            return None
        tied.parts[i], cut = with_vertex(tied.parts[i], Point(end))
        cuts.append(cut)
    start, finish = map(key, cuts)
    metres, edges = Network(tied, cuts).shortest(start, within=most).get(finish, (math.inf, ()))
    return _trace(Way(start, edges))[0] if edges else None


def _straight_on(way: list, rest: list) -> tuple[list, list, float]:
    """Without the ground that the end of `way` shares with the start of `rest`, which would be walked out and back,
    and how much that is of `rest`."""
    back, on, shared = LineString(way[::-1]), LineString(rest), 0.0
    while shared + 10 < min(back.length, on.length) and \
            back.interpolate(shared + 10).distance(substring(on, 0, 2 * shared + TOUCH_M)) < TOUCH_M / 2:
        shared += 10
    if shared < 2 * TOUCH_M:
        return way, rest, 0.0
    cut = on.project(back.interpolate(shared))
    rest = list(substring(on, cut, on.length).coords)
    return [*substring(back, shared, back.length).coords[::-1], rest[0]], rest, cut


def over_tracks(line: Line, ways: list) -> Line:
    """The line with its gaps filled where the map has a track or a road that DOC did not draw."""
    points, gaps, along, done, rest = [line.points[0]], [], 0.0, 0.0, line.points
    while len(rest) > 1:
        p, q = rest[:2]
        rest, step, cut = rest[1:], math.dist(p, q), 0.0
        hole = step > TOUCH_M and any(abs(along - start) < 0.5 for start, _ in line.gaps)
        way = [p, *((hole and _by_track(p, q, ways)) or ()), q]
        if len(way) > 2 and len(rest) > 1:
            way, rest, cut = _straight_on(way, rest)
        length = LineString(way).length
        if hole and len(way) == 2:
            gaps.append((done, done + length))
        points += way[1:]
        along, done = along + step + cut, done + length
    return Line(points, gaps, line.loop, line.start)


def to_a_road(line: Line, tracks: list, roads: list, stated: Stated) -> Line:
    """The line, carried on over the map's tracks to a road where that little makes up the distance DOC gives: DOC may
    draw a walk no further than where another of its walks begins. A long way on could come out in the wrong valley."""
    end, metres = Point(line.points[-1]), LineString(line.points).length
    least, most = (share * (stated.metres or 0) - metres for share in (0.95, 1.05))
    roads, most = unary_union([LineString(r) for r in roads]), min(most, metres / 8)
    if line.loop or stated.form == "return" or not 0 < least <= most or roads.distance(end) < OFF_ROAD_M:
        return line
    tied = Parts([t for t in tracks if LineString(t).distance(end) < most])
    away, i = min(((LineString(p).distance(end), i) for i, p in enumerate(tied.parts)), default=(math.inf, 0))
    if away > TOUCH_M:
        return line
    tied.parts[i], cut = with_vertex(tied.parts[i], end)
    tied.close_touching()
    ways = Network(tied, [cut]).shortest(key(cut), within=most)
    more, edges = min((way for node, way in ways.items() if roads.distance(Point(node)) < TOUCH_M), key=lambda w: w[0], default=(0, ()))
    return Line(line.points + _trace(Way(key(cut), edges))[0], line.gaps, start=line.start) if more >= least else line


def join(parts, roads=(), stated: Stated = Stated(), marker=None) -> Line:
    """`parts` and `roads` are lists of NZTM points. Parts within TOUCH_M are joined and not called a gap."""
    roads = STRtree([LineString(r) for r in roads])

    def to_road(node) -> float:
        found = roads.query_nearest(Point(node), max_distance=5000, return_distance=True)[1] if len(roads) else ()
        return float(found[0]) if len(found) else math.inf

    tied = Parts(parts)
    tied.close_touching()
    if not stated.several:
        tied.bridge()
        if stated.form == "loop":
            network = Network(tied)
            tied.close_holes(network, [n for n in network.ends() if to_road(n) > ROAD_M])
    starts, cuts, at_road = Network(tied).ends(), [], set()
    for group in set(tied.group):
        members = [i for i, g in enumerate(tied.group) if g == group]
        whole = unary_union([LineString(tied.parts[i]) for i in members])
        loose = [n for n in starts if whole.distance(Point(n)) < 0.1]
        # A walk may start where the map has no road: as near to one as it comes, or not much further.
        away = roads.query_nearest(whole, max_distance=OFF_ROAD_M, return_distance=True)[1] if len(roads) else ()
        by_road = max(ROAD_M, 2 * away[0]) if len(away) else ROAD_M
        near_road = {n for n in loose if to_road(n) <= by_road}
        if not near_road:
            # A loop has no loose end to start from, and some walks leave the road part way along.
            reach = 5000 if not loose else by_road if stated.form == "loop" else ROAD_M + 50
            found = roads.query_nearest(whole, max_distance=reach) if len(roads) else ()
            near = nearest_points(whole, roads.geometries[found[0]])[0] if len(found) else Point(tied.parts[members[0]][0])
            if len(found) or not loose:
                i = min(members, key=lambda i: LineString(tied.parts[i]).distance(near))
                tied.parts[i], cut = with_vertex(tied.parts[i], near)
                cuts.append(cut)
                near_road = {key(cut)} if to_road(cut) <= by_road else set()
        at_road |= near_road
    network = Network(tied, cuts)
    starts += [key(c) for c in cuts]
    way = _choose(network, starts, at_road, stated, marker)
    if way is None:
        longest = max((e for edges in network.at.values() for e in edges if not e.gap), key=lambda e: e.metres)
        way = Way(longest.a, (longest,))
    points, gaps = _trace(way)
    if way.turn is not None:
        return Line(points, gaps, way.loop, "unknown" if way.loop else "known")
    first, last = to_road(points[0]), to_road(points[-1])
    if max(first, last) > 2 * min(first, last) + 50:
        line = Line(points, gaps)
        return line if first < last else line.reversed()
    through = max(first, last) <= ROAD_M and stated.form == "one way"
    return Line(points, gaps, start="either road" if through else "unknown")
