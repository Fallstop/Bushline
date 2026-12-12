package nz.bushline.app.storage

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.tracking.TrackVertex
import kotlin.math.roundToLong

/**
 * Two coordinate varints per vertex, plus two for height and time on route points. 0 = absent, 1 = eight raw bytes, otherwise 2 + zigzag(delta).
 * Only encode a scaled value if decoding gives the identical double, including signed zero.
 * Reset predictors at every block. An escape or absent value leaves its predictor unchanged.
 */
internal class VertexBlock {
    companion object {
        const val BLOCK = 1024
        private const val DEGREES = 10_000_000.0
        private const val HEIGHT = 1000.0
    }

    val bytes = ByteArray(BLOCK * 4 * 10)
    private val last = LongArray(4)
    private var cursor = 0

    fun pack(points: List<Pt>, start: Int, count: Int): Int {
        cursor = 0
        last.fill(0)
        for (i in start until start + count) {
            val p = points[i]
            number(0, p.lat, DEGREES)
            number(1, p.lon, DEGREES)
            if (p.ele == null) bytes[cursor++] = 0 else number(2, p.ele!!, HEIGHT)
            if (p.t == null) bytes[cursor++] = 0 else delta(3, p.t!!, p.t!!)
        }
        return cursor
    }

    fun unpack(length: Int, count: Int, points: MutableList<Pt>) {
        cursor = 0
        last.fill(0)
        repeat(count) {
            val lat = readDouble(0, DEGREES, token())
            val lon = readDouble(1, DEGREES, token())
            val height = token()
            val ele = if (height == 0L) null else readDouble(2, HEIGHT, height)
            val time = token()
            points.add(Pt(lat, lon, ele, if (time == 0L) null else readLong(3, time)))
        }
        require(cursor == length)
    }

    /** DOC publishes six decimal places. More precise releases use the same lossless escape as GPX. */
    fun packDoc(points: List<LatLon>, start: Int, count: Int): Int {
        cursor = 0
        last.fill(0)
        for (i in start until start + count) {
            val p = points[i]
            number(0, p.lat, 1e6)
            number(1, p.lon, 1e6)
            if (p.ele == null) bytes[cursor++] = 0 else number(2, p.ele!!, HEIGHT)
        }
        return cursor
    }

    fun unpackDoc(length: Int, count: Int, points: MutableList<LatLon>) {
        cursor = 0
        last.fill(0)
        repeat(count) {
            val lat = readDouble(0, 1e6, token())
            val lon = readDouble(1, 1e6, token())
            val height = token()
            points.add(LatLon(lat, lon, if (height == 0L) null else readDouble(2, HEIGHT, height)))
        }
        require(cursor == length)
    }

    fun packSection(vertices: List<TrackVertex>, start: Int, count: Int): Int {
        cursor = 0
        last.fill(0)
        for (i in start until start + count) {
            val p = vertices[i]
            number(0, p.latitude, DEGREES)
            number(1, p.longitude, DEGREES)
        }
        return cursor
    }

    fun unpackSection(length: Int, count: Int, vertices: MutableList<TrackVertex>) {
        cursor = 0
        last.fill(0)
        repeat(count) {
            vertices.add(TrackVertex(readDouble(0, DEGREES, token()), readDouble(1, DEGREES, token())))
        }
        require(cursor == length)
    }

    private fun number(column: Int, value: Double, scale: Double) {
        val scaled = (value * scale).roundToLong()
        val bits = value.toRawBits()
        if ((scaled / scale).toRawBits() == bits) delta(column, scaled, bits) else raw(bits)
    }

    private fun raw(value: Long) {
        bytes[cursor++] = 1
        for (i in 0..7) bytes[cursor++] = (value ushr (8 * i)).toByte()
    }

    private fun delta(column: Int, value: Long, bits: Long) {
        val d = value - last[column]
        var code = ((d shl 1) xor (d shr 63)) + 2
        if (code == 0L || code == 1L) return raw(bits)
        last[column] = value
        while (code and -128L != 0L) {
            bytes[cursor++] = (code.toInt() or 128).toByte()
            code = code ushr 7
        }
        bytes[cursor++] = code.toByte()
    }

    private fun token(): Long {
        var out = 0L
        for (shift in 0..63 step 7) {
            val b = bytes[cursor++].toInt()
            out = out or ((b and 127).toLong() shl shift)
            if (b >= 0) return out
        }
        error("Invalid vertex")
    }

    private fun readLong(column: Int, code: Long): Long {
        if (code == 1L) {
            var bits = 0L
            for (i in 0..7) bits = bits or ((bytes[cursor++].toLong() and 255L) shl (8 * i))
            return bits
        }
        require(code != 0L)
        val v = code - 2
        val d = (v ushr 1) xor -(v and 1)
        last[column] += d
        return last[column]
    }

    private fun readDouble(column: Int, scale: Double, code: Long): Double {
        val value = readLong(column, code)
        return if (code == 1L) Double.fromBits(value) else value / scale
    }
}
