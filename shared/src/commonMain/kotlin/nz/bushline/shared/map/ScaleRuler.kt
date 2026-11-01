package nz.bushline.shared.map

import nz.bushline.shared.format.Units
import kotlin.math.abs

data class RulerTick(val offset: Double, val major: Boolean, val label: String?)

/** The baseplate edge ruler: ticks at true ground distance for the current map scale. */
object ScaleRuler {
    private val STEPS = listOf(10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 2500, 5000, 10_000, 20_000, 50_000, 100_000)

    fun majorStep(metersPerPixel: Double, minMajorSpacing: Double): Int =
        STEPS.firstOrNull { it / metersPerPixel >= minMajorSpacing } ?: STEPS.last()

    fun ticks(metersPerPixel: Double, width: Double, minMajorSpacing: Double = 52.0): List<RulerTick> {
        require(metersPerPixel > 0 && width > 0)
        val major = majorStep(metersPerPixel, minMajorSpacing)
        val minor = major / 5.0
        val out = mutableListOf<RulerTick>()
        var m = 0.0
        while (m / metersPerPixel <= width) {
            val isMajor = abs(m % major) < 1e-6
            out += RulerTick(m / metersPerPixel, isMajor, if (isMajor) Units.rulerLabel(m) else null)
            m += minor
        }
        return out
    }
}
