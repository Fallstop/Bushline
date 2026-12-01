package nz.bushline.shared.route

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Walking time by the DIN 33466 hiking rule: 4 km/h on the flat; 300 m of climb and 500 m of descent an
 * hour. The larger of the horizontal and vertical times counts in full, the smaller by half.
 */
object WalkingTime {
    fun hours(distanceMetres: Double, climbMetres: Double, descentMetres: Double): Double {
        val flat = distanceMetres.coerceAtLeast(0.0) / 4_000.0
        val vertical = climbMetres.coerceAtLeast(0.0) / 300.0 + descentMetres.coerceAtLeast(0.0) / 500.0
        return max(flat, vertical) + min(flat, vertical) / 2
    }

    /** Whole quarter hours, never less than one: a walk always takes some time. */
    fun quarters(hours: Double): Int = (hours * 4).roundToInt().coerceAtLeast(1)

    /** "7½ h", "45 min": rounded to the quarter hour. It is an estimate; the page says so where it explains the rule. */
    fun label(hours: Double): String {
        val q = quarters(hours)
        if (q < 4) return "${q * 15} min"
        val whole = q / 4
        val part = when (q % 4) { 1 -> "¼"; 2 -> "½"; 3 -> "¾"; else -> "" }
        return "$whole$part h"
    }
}
