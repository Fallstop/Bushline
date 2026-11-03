package nz.bushline.shared.format

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Display formatting kept platform-free so every client shows identical numbers. */
object Units {
    fun distance(m: Double): String = when {
        m.roundToInt() < 1000 -> "${m.roundToInt()} m"
        m < 10_000 -> "${fixed(m / 1000, 2)} km"
        else -> "${fixed(m / 1000, 1)} km"
    }

    fun rulerLabel(m: Double): String = when {
        m == 0.0 -> "0"
        m >= 1000 -> "${trim(m / 1000)} km"
        else -> "${m.roundToInt()} m"
    }

    fun degrees(deg: Double): String = "${((deg.roundToInt() % 360 + 360) % 360).toString().padStart(3, '0')}°"

    /** Groups digits in threes with spaces, as on NZ Topo50 grid labels. */
    fun grid(value: Double): String = value.roundToLong().toString().reversed().chunked(3).joinToString(" ").reversed()

    fun latLon(lat: Double, lon: Double): String =
        "${fixed(abs(lat), 5)}° ${if (lat < 0) "S" else "N"}  ${fixed(abs(lon), 5)}° ${if (lon < 0) "W" else "E"}"

    fun bytes(b: Long): String = when {
        b < 1000 -> "$b B"
        b < 1_000_000 -> "${fixed(b / 1000.0, 1)} kB"
        b < 1_000_000_000 -> "${fixed(b / 1_000_000.0, 1)} MB"
        else -> "${fixed(b / 1_000_000_000.0, 2)} GB"
    }

    /** Thousands separator for counts and elevations. */
    fun number(n: Double): String {
        val s = abs(n.roundToLong()).toString().reversed().chunked(3).joinToString(",").reversed()
        return if (n < -0.5) "-$s" else s
    }

    fun fixed(v: Double, decimals: Int): String {
        var factor = 1L
        repeat(decimals) { factor *= 10 }
        val scaled = (abs(v) * factor).roundToLong()
        val whole = scaled / factor
        val frac = (scaled % factor).toString().padStart(decimals, '0')
        val sign = if (v < 0 && scaled != 0L) "-" else ""
        return if (decimals == 0) "$sign$whole" else "$sign$whole.$frac"
    }

    /** Exact to the metre with no trailing zeros, so a 250 m step reads 1.25 km, never a rounded 1.3 km. */
    private fun trim(v: Double): String = fixed(v, 3).trimEnd('0').trimEnd('.')
}
