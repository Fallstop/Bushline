package nz.bushline.shared.watch

import nz.bushline.shared.geo.NztmPoint

/**
 * A walk that a watch recorded, as LINE brings it (pebble/docs/formats.md, "Messages"): the twin of pebble/app/phone/fixes.ts.
 * Times are in seconds. The figures are as the watch counted them.
 */
class WristWalk(val name: String, val metres: Long, val seconds: Long, val climb: Int, val descent: Int, val points: List<Point>) {
    /** [starts] a new line, after a pause or a gap. */
    data class Point(val time: Long, val at: NztmPoint, val height: Int?, val starts: Boolean)

    companion object {
        const val VERSION = 1

        /** The points as far as they are whole. Throws an IllegalArgumentException if nothing can be made of the rest. */
        fun decode(bytes: ByteArray): WristWalk = with(WatchReader(bytes)) {
            require(u8() == VERSION) { "A walk of another version" }
            WristWalk(str8(), u32(), u32(), u16(), u16(), points())
        }

        private fun WatchReader.points(): List<Point> {
            val points = ArrayList<Point>()
            var time = 0L
            var e = 0L
            var n = 0L
            var height = 0L
            try {
                while (left > 0) {
                    val head = varint()
                    val east = e + zigzag()
                    val north = n + zigzag()
                    val rise = varint()
                    time += head ushr 1
                    e = east
                    n = north
                    // After a point without one it is told from 0.
                    height = if (rise == 0L) 0 else height + if (rise % 2 == 1L) rise / 2 else -rise / 2
                    points += Point(time, NztmPoint(e.toDouble(), n.toDouble()), height.toInt().takeIf { rise != 0L }, head % 2 == 1L)
                }
            } catch (_: IllegalArgumentException) {
                // Cut short.
            }
            return points
        }
    }
}
