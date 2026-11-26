package nz.bushline.shared.doc

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon

/**
 * A guide feature's geometry as the index needs it: its first position and, for a line, the box around
 * it. Walks were Points at their start until the 2026-11-26 guide, which gives most of them DOC's line
 * (a MultiLineString); both forms must read, and any other form reads as no position.
 */
internal class GeometrySummary {
    var type: String? = null
    var first: LatLon? = null
    private var count = 0
    private var west = Double.MAX_VALUE; private var south = Double.MAX_VALUE
    private var east = -Double.MAX_VALUE; private var north = -Double.MAX_VALUE

    fun add(p: LatLon) {
        if (count++ == 0) first = p
        west = minOf(west, p.lon); east = maxOf(east, p.lon); south = minOf(south, p.lat); north = maxOf(north, p.lat)
    }

    val isLine: Boolean get() = type == "LineString" || type == "MultiLineString"

    /** The box around a line's vertices; a Point has none. */
    val bounds: BoundingBox? get() = if (isLine && count >= 2) BoundingBox(west, south, east, north) else null
}

/** Reads a `geometry` value; with [lines] it also collects every line's vertices, each line its own list. */
internal fun JsonBytes.geometry(lines: MutableList<MutableList<LatLon>>? = null): GeometrySummary {
    val g = GeometrySummary()
    if (peek() != '{'.code) { skip(); return g }
    var coordinates = -1
    obj { k ->
        when (k) {
            "type" -> g.type = textOrSkip()
            "coordinates" -> { peek(); coordinates = i; skip() }
            else -> skip()
        }
    }
    if (coordinates < 0 || (g.type != "Point" && !g.isLine)) return g
    val back = i
    i = coordinates
    if (g.type == "LineString") lines?.add(ArrayList())
    coordinates(g, lines)
    i = back
    return g
}

/** Any nesting of positions; an array whose elements are positions starts a new line. */
private fun JsonBytes.coordinates(g: GeometrySummary, lines: MutableList<MutableList<LatLon>>?) {
    if (peek() != '['.code) { skip(); return }
    if (startsWithNumber()) {
        val p = position()
        g.add(p)
        lines?.lastOrNull()?.add(p)
        return
    }
    val back = i
    expect('[')
    val positions = peek() == '['.code && startsWithNumber()
    i = back
    if (positions && g.type == "MultiLineString") lines?.add(ArrayList())
    array { coordinates(g, lines) }
}

/** True when the array here starts with a number, i.e. it is one position rather than a list of them. */
internal fun JsonBytes.startsWithNumber(): Boolean {
    val back = i
    expect('[')
    val c = peek()
    i = back
    return c == '-'.code || c in '0'.code..'9'.code
}

/** `[lon, lat]`, ignoring any height. */
internal fun JsonBytes.position(): LatLon {
    expect('[')
    val lon = number()
    expect(',')
    val lat = number()
    while (take(',')) skip()
    expect(']')
    return LatLon(lat = lat, lon = lon)
}
