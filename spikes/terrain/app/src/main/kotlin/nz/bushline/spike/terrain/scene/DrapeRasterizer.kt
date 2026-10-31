package nz.bushline.spike.terrain.scene

import nz.bushline.spike.terrain.elevation.HeightGrid
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Engineering drape derived from the height grid: hypsometric tint, hillshade, a 0.01 degree graticule and a
 * magenta hatch over nodata. Row 0 of the output is the NORTH edge (Android bitmap order), as SurfaceImage expects.
 */
object DrapeRasterizer {
    const val NODATA_A = 0xFFFF00FF.toInt()
    const val NODATA_B = 0xFF200020.toInt()
    private const val GRATICULE_DEG = 0.01

    fun rasterize(grid: HeightGrid, width: Int, height: Int): IntArray {
        val (lo, hi) = grid.validRange ?: (0f to 1f)
        val span = (hi - lo).coerceAtLeast(1f)
        val dLat = grid.deltaLatitude / (height - 1)
        val dLon = grid.deltaLongitude / (width - 1)
        val mPerLat = 111_132.0
        val mPerLon = 111_320.0 * cos(Math.toRadians(grid.minLatitude + grid.deltaLatitude / 2))
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val lat = grid.maxLatitude - y * dLat
            for (x in 0 until width) {
                val lon = grid.minLongitude + x * dLon
                val h = grid.sample(lat, lon)
                out[y * width + x] = if (h == null) {
                    if ((x + y) / 6 % 2 == 0) NODATA_A else NODATA_B
                } else {
                    val east = grid.sample(lat, (lon + dLon).coerceAtMost(grid.maxLongitude)) ?: h
                    val north = grid.sample((lat + dLat).coerceAtMost(grid.maxLatitude), lon) ?: h
                    val shade = hillshade((east - h) / (dLon * mPerLon), (north - h) / (dLat * mPerLat))
                    val base = tint((h - lo) / span)
                    val onGraticule = isGraticule(lat, dLat) || isGraticule(lon, dLon)
                    if (onGraticule) 0xFF101010.toInt() else scale(base, shade)
                }
            }
        }
        return out
    }

    private fun isGraticule(value: Double, step: Double): Boolean {
        val r = ((value % GRATICULE_DEG) + GRATICULE_DEG) % GRATICULE_DEG
        return r < step || GRATICULE_DEG - r < step * 0.5
    }

    /** Lambert shading with light from the north-west, 45 degrees up. */
    private fun hillshade(dzdx: Double, dzdy: Double): Double {
        val nx = -dzdx
        val ny = -dzdy
        val norm = sqrt(nx * nx + ny * ny + 1.0)
        val l = 1.0 / sqrt(3.0)
        val lambert = (nx * -l + ny * l + 1.0 * l) / norm
        return (0.35 + 0.65 * lambert.coerceIn(0.0, 1.0))
    }

    private fun tint(t: Float): Int {
        val c = t.coerceIn(0f, 1f)
        val r = (60 + 170 * c).toInt()
        val g = (120 + 90 * c - 60 * c * c).toInt()
        val b = (70 + 120 * c * c).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun scale(argb: Int, f: Double): Int {
        val r = (((argb shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((argb shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((argb and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
