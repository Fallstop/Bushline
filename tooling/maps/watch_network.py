"""The parts of a walk as a network, and the ways through it."""
import heapq
import math
from collections import defaultdict
from dataclasses import dataclass

from shapely.geometry import LineString, Point
from shapely.ops import nearest_points, unary_union

TOUCH_M = 30.0
HOLE_M = 2500.0
SLIVER_M = 60.0


def key(p) -> tuple:
    return round(p[0], 2), round(p[1], 2)


@dataclass(frozen=True, eq=False)
class Edge:
    a: tuple
    b: tuple
    points: tuple
    metres: float
    gap: bool = False

    def leaving(self, node) -> tuple:
        return self.points if node == self.a else self.points[::-1]

    def other(self, node) -> tuple:
        return self.b if node == self.a else self.a


@dataclass(frozen=True)
class Way:
    """Edges from `start`. In a loop those from `turn` on come back to where they left the rest, the tail."""
    start: tuple
    edges: tuple
    turn: int | None = None

    @property
    def track(self) -> float:
        return sum(e.metres for e in self.edges if not e.gap)

    @property
    def gaps(self) -> float:
        return sum(e.metres for e in self.edges if e.gap)

    @property
    def tail(self) -> float:
        return sum(e.metres for e in self.edges[:self.turn]) if self.turn is not None else 0.0

    @property
    def circuit(self) -> float:
        return self.track + self.gaps - self.tail if self.turn is not None else 0.0

    @property
    def loop(self) -> bool:
        """The walker comes back to the start: round a loop, and along a tail no longer than the loop."""
        return self.circuit > 0 and self.tail <= self.circuit


def with_vertex(points: list, at: Point) -> tuple[list, tuple]:
    """The nearest point of the line to `at`, as a vertex of it."""
    line = LineString(points)
    along = line.project(at)
    seen = 0.0
    for i, (p, q) in enumerate(zip(points, points[1:])):
        step = math.dist(p, q)
        if along <= seen + step or i == len(points) - 2:
            for vertex, distance in ((p, along - seen), (q, seen + step - along)):
                if distance < 0.5:
                    return points, vertex
            new = line.interpolate(along).coords[0]
            return points[:i + 1] + [new] + points[i + 1:], new
        seen += step
    raise AssertionError("a line with no segments")


class Parts:
    """The parts of a walk while they are being tied together. `ties` are the straight pieces between them."""

    def __init__(self, parts):
        self.parts = [list(p) for p in parts]
        self.ties: list[tuple[tuple, tuple]] = []
        self.group = list(range(len(self.parts)))

    def _merge(self, i, j):
        old, new = self.group[i], self.group[j]
        self.group = [new if g == old else g for g in self.group]

    def tie(self, end: tuple, i: int, j: int):
        self.parts[j], vertex = with_vertex(self.parts[j], Point(end))
        self.ties.append((end, vertex))
        self._merge(i, j)

    def close_touching(self):
        """Ties each end to the parts it touches, or else to the nearest thing within TOUCH_M."""
        for i, part in enumerate(self.parts):
            for j in range(i):
                if self.group[i] != self.group[j] and LineString(part).crosses(LineString(self.parts[j])):
                    self._merge(i, j)
        for i in range(len(self.parts)):
            first, last = self.parts[i][0], self.parts[i][-1]
            for end, own in ((first, last), (last, first)):
                others = [(LineString(p).distance(Point(end)), j) for j, p in enumerate(self.parts) if j != i]
                touching = [j for distance, j in others if distance < 0.01]
                nearest, j = min(others, default=(math.inf, i))
                for j in touching or [j] * (nearest <= TOUCH_M):
                    self.tie(end, i, j)
                if not touching and nearest > TOUCH_M and own != end and math.dist(end, own) <= TOUCH_M \
                        and LineString(self.parts[i]).length > 5 * TOUCH_M:
                    self.ties.append((end, own))

    def close_holes(self, network: "Network", ends: list):
        """Ties loose ends across a hole in a loop, where the way round by track is far longer."""
        for i, a in enumerate(ends):
            round_by = network.shortest(a)
            for b in ends[:i]:
                if math.dist(a, b) < min(HOLE_M, round_by[b][0] / 10):
                    self.ties.append((a, b))

    def bridge(self):
        """Ties the groups into one by the shortest gaps, from a loose end where a group has one."""
        while len(set(self.group)) > 1:
            best = None
            for i, part in enumerate(self.parts):
                for j, other in enumerate(self.parts):
                    if self.group[i] == self.group[j]:
                        continue
                    line = LineString(other)
                    if part[0] == part[-1]:
                        near = nearest_points(LineString(part), line)[0]
                        options = [(near.distance(line), None, near)]
                    else:
                        options = [(line.distance(Point(end)), end, None) for end in (part[0], part[-1])]
                    for distance, end, near in options:
                        if best is None or distance < best[0]:
                            best = distance, i, j, end, near
            _, i, j, end, near = best
            if end is None:
                self.parts[i], end = with_vertex(self.parts[i], near)
            self.tie(end, i, j)


class Network:
    def __init__(self, parts: Parts, cuts=()):
        self.at = defaultdict(list)
        cuts = {key(c) for c in cuts} | {key(c) for tie in parts.ties for c in tie}
        noded = unary_union([LineString(p) for p in parts.parts])
        for line in getattr(noded, "geoms", [noded]):
            points = list(line.coords)
            piece = [points[0]]
            for p in points[1:]:
                piece.append(p)
                if key(p) in cuts or p == points[-1]:
                    self._add(piece, False)
                    piece = [p]
        for a, b in sorted({tuple(sorted(tie)) for tie in parts.ties}):
            self._add([a, b], math.dist(a, b) > TOUCH_M)
        self._drop_slivers()

    def _drop_slivers(self):
        """Loops too small to be anything but two drawings of one junction."""
        short = {e for edges in self.at.values() for e in edges if e.metres < SLIVER_M}
        for edge in sorted(short, key=lambda e: (len(e.points), e.metres, e.a, e.b)):
            self._remove(edge)
            other = self.shortest(edge.a, within=SLIVER_M - edge.metres)
            if edge.b not in other:
                self._put(edge)

    def _remove(self, edge):
        self.at[edge.a].remove(edge)
        self.at[edge.b].remove(edge)

    def _put(self, edge):
        self.at[edge.a].append(edge)
        self.at[edge.b].append(edge)

    def _add(self, points, gap):
        if len(points) > 3 and key(points[0]) == key(points[-1]):
            # In two halves, so that no edge comes back to its own start.
            half = len(points) // 2
            self._add(points[:half + 1], gap)
            return self._add(points[half:], gap)
        metres = LineString(points).length if len(points) > 1 else 0
        edge = Edge(key(points[0]), key(points[-1]), tuple(points), metres, gap)
        if edge.a != edge.b:
            self._put(edge)

    def ends(self) -> list:
        """Where track stops, whether or not a gap leads on from there."""
        return [n for n, edges in self.at.items() if sum(not e.gap for e in edges) == 1]

    def shortest(self, start, dear=frozenset(), within=math.inf) -> dict:
        """The length and the edges of the way to every node; the `dear` edges count three times."""
        found, queue, order = {}, [(0.0, 0, start, ())], 0
        while queue:
            metres, _, node, edges = heapq.heappop(queue)
            if node in found:
                continue
            found[node] = metres, edges
            for edge in self.at[node]:
                order += 1
                cost = edge.metres * (3 if edge in dear else 1)
                if metres + cost <= within:
                    heapq.heappush(queue, (metres + cost, order, edge.other(node), edges + (edge,)))
        return found

    def plain_ways(self, start, ends, shortest: dict):
        """The shortest way to every end, and to every node and back by another way."""
        for end in ends - {start}:
            if end in shortest:
                yield Way(start, shortest[end][1])
        for node, (_, there) in shortest.items():
            back = self.shortest(node, frozenset(there))[start][1]
            turn = next((i for i, (a, b) in enumerate(zip(there, back[::-1])) if a is not b), len(there))
            if turn < len(there) and not set(there[turn:]) & set(back):
                yield Way(start, there + back[:len(back) - turn], turn)

    def ways(self, start, ends, budget: int):
        """Every way from `start` that ends at another end, or meets itself, until the budget is spent."""
        stack = [(start, (), (start,))]
        while stack and budget:
            budget -= 1
            node, edges, nodes = stack.pop()
            if edges and node in ends:
                yield Way(start, edges)
            for edge in sorted(self.at[node], key=lambda e: e.metres):
                if edges and edge is edges[-1]:
                    continue
                other = edge.other(node)
                if other in nodes:
                    yield Way(start, edges + (edge,), nodes.index(other))
                else:
                    stack.append((other, edges + (edge,), nodes + (other,)))
