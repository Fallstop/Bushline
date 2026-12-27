"""The route blob a watch follows: pebble/docs/formats.md, "Route"."""
import math
import struct
from bisect import bisect_right
from dataclasses import dataclass, replace

import numpy as np

MAX_BYTES, MAX_POINTS, MAX_STOPS, MAX_MARKS = 4096, 900, 24, 24
HEIGHTS = 128
FINISH = 15
NO_TRACK = 2
SIMPLIFY_M, COARSER, COARSEST_M = 5.0, 1.25, 1000.0


class TooLong(ValueError):
    """Fewer points would fit."""


@dataclass(frozen=True)
class Stop:
    along: float
    kind: int
    id: int
    name: str


@dataclass(frozen=True)
class Mark:
    start: float
    end: float
    kind: int


@dataclass(frozen=True)
class Route:
    name: str
    points: list[tuple[float, float]]
    metres: float
    climb: float
    descent: float
    minutes: float
    loop: bool = False
    heights: tuple[float, ...] = ()
    stops: tuple[Stop, ...] = ()
    marks: tuple[Mark, ...] = ()


def nearest(value: float) -> int:
    """Halves go up, as JavaScript's Math.round has them; Python's round() goes to even."""
    return math.floor(value + 0.5)


def cut(text: str, limit: int) -> bytes:
    return text.encode()[:limit].decode(errors="ignore").encode()


def _str8(text: str, limit: int) -> bytes:
    raw = cut(text, limit)
    return bytes([len(raw)]) + raw


def _varint(value: int) -> bytes:
    zigzag = value * 2 if value >= 0 else -value * 2 - 1
    out = bytearray()
    while zigzag > 127:
        out.append(zigzag & 127 | 128)
        zigzag >>= 7
    out.append(zigzag)
    return bytes(out)


def _alongs(line, metres: float) -> list[float]:
    """How far along a line each point is, scaled to `metres` in all."""
    total, all_ = 0.0, [0.0]
    for (ax, ay), (bx, by) in zip(line, line[1:]):
        total += math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
        all_.append(total)
    return [at * metres / total if total else 0.0 for at in all_]


def _moved(along: float, start: list[float], end: list[float]) -> float:
    """A distance along one line as that along another, whose points `start` and `end` give in turn."""
    low = min(max(bisect_right(start, along) - 1, 0), len(start) - 2)
    span = start[low + 1] - start[low]
    return end[low] + (end[low + 1] - end[low]) * min(1.0, (along - start[low]) / span) if span else end[low]


def _on_the_drawn_line(route: Route, whole: list[float], drawn: list[float]) -> Route:
    """The watch only has the points it is sent, and scales their length evenly to the true one, so what lies
    between two of them is put there by the same scale. `whole` says how far along the full line each point is."""
    def height(i: int) -> float:
        at = _moved(route.metres * i / (HEIGHTS - 1), drawn, whole) / route.metres * (HEIGHTS - 1)
        low = min(math.floor(at), HEIGHTS - 2)
        return route.heights[low] + (route.heights[low + 1] - route.heights[low]) * (at - low)
    return replace(
        route, heights=tuple(height(i) for i in range(len(route.heights))),
        stops=tuple(replace(s, along=_moved(s.along, whole, drawn)) for s in route.stops),
        marks=tuple(replace(m, start=_moved(m.start, whole, drawn), end=_moved(m.end, whole, drawn)) for m in route.marks))


def encode(route: Route, whole: list[float] | None = None) -> bytes:
    """The points as given. A ValueError for what the watch would refuse."""
    if len(route.points) < 2:
        raise ValueError("a route needs two points")
    if len(route.points) > MAX_POINTS:
        raise TooLong(f"{len(route.points)} points")
    if len(route.heights) not in (0, HEIGHTS) or len(route.stops) > MAX_STOPS or len(route.marks) > MAX_MARKS:
        raise ValueError("wrong number of heights, stops or marks")
    points = [(nearest(e), nearest(n)) for e, n in route.points]
    origin = tuple((min(axis) + max(axis)) // 2 for axis in zip(*points))
    shift = 0
    while True:
        units = [tuple(nearest((v - o) / (1 << shift)) for v, o in zip(p, origin)) for p in points]
        if all(-32768 <= v <= 32767 for p in units for v in p):
            break
        shift += 1
    if len(set(units)) == 1 or not nearest(route.metres):
        raise ValueError("a route that goes nowhere")
    if whole:
        route = _on_the_drawn_line(route, whole, _alongs(units, route.metres))

    out = bytearray(struct.pack("<BB", 1, bool(route.heights) | route.loop << 1))
    out += _str8(route.name, 40)
    out += struct.pack("<IHHHBiiH", *map(nearest, (route.metres, route.climb, route.descent, route.minutes)),
                       shift, *origin, len(units))
    e = n = 0
    for x, y in units:
        out += _varint(x - e) + _varint(y - n)
        e, n = x, y
    out += struct.pack(f"<B{len(route.heights)}h", len(route.heights), *map(nearest, route.heights))
    out.append(len(route.stops))
    for stop in route.stops:
        out += struct.pack("<IBI", nearest(stop.along), stop.kind, stop.id) + _str8(stop.name, 30)
    out.append(len(route.marks))
    for mark in route.marks:
        out += struct.pack("<IIB", nearest(mark.start), nearest(mark.end), mark.kind)
    if len(out) > MAX_BYTES:
        raise TooLong(f"{len(out)} bytes")
    return bytes(out)


def worths(line) -> np.ndarray:
    """For each point, the tolerance at which Douglas-Peucker drops it, or 0 if that is under SIMPLIFY_M: `worths`
    of pebble/common/phone/route.ts, sum for sum."""
    points = np.asarray(line, dtype=float)
    worth, todo = np.zeros(len(points)), [(0, len(points) - 1, math.inf)]
    worth[[0, -1]] = math.inf
    while todo:
        first, last, limit = todo.pop()
        if last - first < 2:
            continue
        (x, y), (dx, dy) = (points[first + 1:last] - points[first]).T, points[last] - points[first]
        along, square = x * dx + y * dy, dx * dx + dy * dy
        part = np.clip(along / square, 0, 1) if square else 0
        x, y = x - part * dx, y - part * dy
        apart = x * x + y * y
        at = int(apart.argmax())
        if apart[at] > SIMPLIFY_M * SIMPLIFY_M:
            here = worth[first + 1 + at] = min(limit, math.sqrt(apart[at]))
            todo += [(first, first + 1 + at, here), (first + 1 + at, last, here)]
    return worth


def encode_simplified(route: Route) -> tuple[bytes, float]:
    """The blob, and the tolerance in metres its line was simplified to."""
    worth, whole, tolerance = worths(route.points), _alongs(route.points, route.metres), SIMPLIFY_M
    while True:
        kept = np.flatnonzero(worth > tolerance)
        try:
            return encode(replace(route, points=[route.points[i] for i in kept]), [whole[i] for i in kept]), tolerance
        except TooLong:
            tolerance *= COARSER
            if tolerance > COARSEST_M:
                raise
