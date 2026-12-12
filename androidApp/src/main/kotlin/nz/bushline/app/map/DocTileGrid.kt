package nz.bushline.app.map

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.geo.LatLon
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.tan

/**
 * A read-only index for one DOC overlay. Project each point once onto a fixed global grid, then
 * clip in exactly the same pixel space in neighbouring tiles. A row index keeps the index small
 * even for lines with large bounding boxes. Tiles and their scratch buffers don't outlive a fetch.
 */
internal class DocTileGrid(private val id: String, doc: DocSnapshot) {
    private val points = id != DocMapFiles.TRACKS
    private val rows = arrayOfNulls<ArrayList<Shape>>(1 shl ROW_Z)

    private class Shape(
        val asset: String, val name: String, val category: Int, val closed: Boolean,
        val west: Int, val north: Int, val east: Int, val south: Int, val xy: IntArray,
    )

    init {
        if (points) {
            val places = when (id) {
                DocMapFiles.HUTS -> doc.huts
                DocMapFiles.CAMPSITES -> doc.campsites
                else -> error("Unknown DOC overlay")
            }
            for (p in places) add(p.assetId, p.name, 0, false, listOf(p.position))
        } else for (track in doc.tracks) {
            val kind = when (DocMapFiles.trackClass(track.category)) {
                "walk" -> 0
                "route" -> 2
                else -> 1
            }
            val status = track.userStatus?.trim()
            val closed = status.equals("CLSD", true) || status.equals("CLOSED", true)
            for (part in track.parts) if (part.size >= 2) add(track.assetId, track.name, kind, closed, part)
        }
    }

    private fun add(asset: String, name: String, kind: Int, closed: Boolean, line: List<LatLon>) {
        var west = Int.MAX_VALUE
        var north = WORLD
        var east = Int.MIN_VALUE
        var south = 0
        val xy = IntArray(line.size * 2)
        var i = 0
        for (p in line) {
            var x = Math.round((p.lon / 360.0 + 0.5) * WORLD).toInt()
            if (i > 0) {
                val dx = x - xy[i-2]
                if (dx > WORLD/2) x -= WORLD else if (dx < -WORLD/2) x += WORLD
            }
            val y = Math.round((0.5 - asinh(tan(p.lat.coerceIn(-85.051129, 85.051129) * PI / 180.0)) / (2*PI)) * WORLD)
                .toInt().coerceIn(0, WORLD-1)
            xy[i++] = x
            xy[i++] = y
            west = minOf(west, x); east = maxOf(east, x)
            north = minOf(north, y); south = maxOf(south, y)
        }
        val shape = Shape(asset, name, kind, closed, west, north, east, south, xy)
        for (r in (north shr ROW_SHIFT)..(south shr ROW_SHIFT)) {
            val row = rows[r] ?: ArrayList<Shape>().also { rows[r] = it }
            row.add(shape)
        }
    }

    fun tile(z: Int, x: Int, y: Int): ByteArray {
        require(z in 0..14 && x in 0 until (1 shl z) && y in 0 until (1 shl z))
        val shift = BITS - z - 13 // 8192 units per tile
        val unit = 1 shl shift
        val half = unit / 2
        val size = DocMvt.EXTENT shl shift
        val padding = DocMvt.GUTTER shl shift
        val left = x * size
        val top = y * size
        val west = left - padding
        val east = left + size + padding
        val north = maxOf(0, top - padding)
        val south = minOf(WORLD - 1, top + size + padding)
        val firstRow = north shr ROW_SHIFT
        var output: DocMvt? = null
        for (r in firstRow..(south shr ROW_SHIFT)) {
            val row = rows[r] ?: continue
            for (s in row) {
                // A shape in two rows is emitted just once.
                if (r != firstRow && s.north shr ROW_SHIFT < r) continue
                if (s.south < north || s.north > south) continue
                val wrap = when { s.east < west -> WORLD; s.west > east -> -WORLD; else -> 0 }
                if (s.east + wrap < west || s.west + wrap > east) continue
                val tile = output ?: DocMvt(id, points).also { output = it }
                val dx = wrap + half - left
                val dy = half - top
                val a = s.xy
                var u = (a[0] + dx) shr shift
                var v = (a[1] + dy) shr shift
                if (points) tile.point(u, v)
                else {
                    var i = 2
                    while (i < a.size) {
                        val u1 = (a[i++] + dx) shr shift
                        val v1 = (a[i++] + dy) shr shift
                        tile.edge(u, v, u1, v1)
                        u = u1
                        v = v1
                    }
                }
                tile.finish(s.asset, s.name, s.category, s.closed)
            }
        }
        return output?.tile() ?: EMPTY
    }

    private companion object {
        const val ROW_Z = 9
        const val BITS = 29
        const val WORLD = 1 shl BITS
        const val ROW_SHIFT = BITS - ROW_Z
        val EMPTY = ByteArray(0)
    }
}
