package nz.bushline.shared.elevation

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

/** EPSG:4167 degrees, deliberately not interchangeable with geo.LatLon (WGS84). */
data class Nzgd2000Position(val longitude: Double, val latitude: Double) {
    init {
        require(longitude.isFinite() && longitude in -180.0..180.0)
        require(latitude.isFinite() && latitude in -90.0..90.0)
    }
}

data class ElevationProvenance(
    val fixtureId: String,
    val gridId: String,
    val sourceUrl: String,
    val attribution: String,
    val licenceUrl: String,
    val captureDates: String,
    val modifications: String,
    val encodedHeightSha256: String,
    val encodedMaskSha256: String,
) {
    init {
        require(listOf(fixtureId, gridId, sourceUrl, attribution, licenceUrl, captureDates, modifications)
            .all { it.isNotBlank() })
        require(listOf(encodedHeightSha256, encodedMaskSha256)
            .all { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } })
    }
}

/** Decoded format only; the adapter must validate compressed identity before bounded decompression. */
data class ElevationGridSpec(
    val width: Int,
    val heightRows: Int,
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
    val scaleMetres: Double,
    val horizontalCrs: String = "EPSG:4167",
    val verticalCrs: String = "EPSG:7839",
    val encoding: String = "<i2",
    val byteOrder: String = "little",
    val rowOrder: String = "south-to-north",
    val maskEncoding: String = "LSB-first",
) {
    init {
        require(width >= 2 && heightRows >= 2 && width <= 4096 && heightRows <= 4096)
        require(width.toLong() * heightRows <= MAX_POSTS)
        require(west.isFinite() && east.isFinite() && west >= -180 && east <= 180 && west < east)
        require(south.isFinite() && north.isFinite() && south >= -90 && north <= 90 && south < north)
        require(scaleMetres.isFinite() && scaleMetres > 0 && scaleMetres <= 1_000)
        require(horizontalCrs == "EPSG:4167" && verticalCrs == "EPSG:7839")
        require(encoding == "<i2" && byteOrder == "little")
        require(rowOrder == "south-to-north" && maskEncoding == "LSB-first")
    }

    val postCount: Int get() = width * heightRows
    val decodedHeightBytes: Int get() = postCount * 2
    val decodedMaskBytes: Int get() = (postCount + 7) / 8

    companion object { const val MAX_POSTS = 1_100_000 }
}

class ElevationGrid(
    val spec: ElevationGridSpec,
    val provenance: ElevationProvenance,
    decodedHeights: ByteArray,
    decodedMask: ByteArray,
) {
    private val heights: ByteArray
    private val mask: ByteArray
    val validPosts: Int

    init {
        require(decodedHeights.size == spec.decodedHeightBytes) { "Decoded height length mismatch" }
        require(decodedMask.size == spec.decodedMaskBytes) { "Decoded mask length mismatch" }
        val remainder = spec.postCount % 8
        require(remainder == 0 || (decodedMask.last().toInt() and 255) ushr remainder == 0) {
            "Nonzero mask padding"
        }
        heights = decodedHeights.copyOf()
        mask = decodedMask.copyOf()
        validPosts = mask.sumOf { (it.toInt() and 255).countOneBits() }
    }

    fun sample(position: Nzgd2000Position): Double? = sample(position.longitude, position.latitude)

    /** NZVD2016 metres, or null outside the rectangle/mask (including non-finite input). */
    fun sample(longitude: Double, latitude: Double): Double? {
        if (!longitude.isFinite() || !latitude.isFinite() || longitude !in spec.west..spec.east ||
            latitude !in spec.south..spec.north) return null
        return sampleGrid(x(longitude), y(latitude))
    }

    private fun x(lon: Double) = (lon - spec.west) / (spec.east - spec.west) * (spec.width - 1)
    private fun y(lat: Double) = (lat - spec.south) / (spec.north - spec.south) * (spec.heightRows - 1)
    private fun snap(value: Double): Double = round(value).takeIf { abs(value - it) < 1e-9 } ?: value

    private fun sampleGrid(x: Double, y: Double): Double? {
        val sx = snap(x)
        val sy = snap(y)
        val col = minOf(sx.toInt(), spec.width - 2)
        val row = minOf(sy.toInt(), spec.heightRows - 2)
        val u = sx - col
        val v = sy - row
        var result = 0.0
        for (dy in 0..1) for (dx in 0..1) {
            val weight = (if (dx == 0) 1 - u else u) * (if (dy == 0) 1 - v else v)
            if (weight == 0.0) continue
            val index = (row + dy) * spec.width + col + dx
            if ((mask[index / 8].toInt() and (1 shl (index % 8))) == 0) return null
            val offset = index * 2
            val raw = ((heights[offset].toInt() and 255) or (heights[offset + 1].toInt() shl 8)).toShort()
            result += weight * (raw.toDouble() * spec.scaleMetres)
        }
        return result
    }

    /** Require every potentially contributing post, not just a possibly snapped midpoint. */
    internal fun supportsSegment(a: Nzgd2000Position, b: Nzgd2000Position, budget: CoverageBudget): Boolean {
        budget.use()
        if (sample(a) == null || sample(b) == null) return false
        val ax = x(a.longitude)
        val ay = y(a.latitude)
        val dx = x(b.longitude) - ax
        val dy = y(b.latitude) - ay
        val stepX = if (dx > 0) 1 else -1
        val stepY = if (dy > 0) 1 else -1
        var edgeX = if (dx > 0) floor(ax) + 1 else ceil(ax) - 1
        var edgeY = if (dy > 0) floor(ay) + 1 else ceil(ay) - 1
        var t = 0.0
        while (t < 1.0) {
            val tx = if (dx == 0.0) Double.POSITIVE_INFINITY else (edgeX - ax) / dx
            val ty = if (dy == 0.0) Double.POSITIVE_INFINITY else (edgeY - ay) / dy
            val end = minOf(1.0, tx, ty)
            budget.use()
            if (!supportsEnvelope(ax + dx * t, ay + dy * t,
                    ax + dx * end, ay + dy * end)) return false
            if (tx <= end) edgeX += stepX
            if (ty <= end) edgeY += stepY
            t = end
        }
        return true
    }

    private fun supportsEnvelope(ax: Double, ay: Double, bx: Double, by: Double): Boolean {
        // Snapping is monotone: these extents include every post needed anywhere in the span.
        val firstCol = floor(snap(minOf(ax, bx))).toInt().coerceIn(0, spec.width - 1)
        val lastCol = ceil(snap(maxOf(ax, bx))).toInt().coerceIn(0, spec.width - 1)
        val firstRow = floor(snap(minOf(ay, by))).toInt().coerceIn(0, spec.heightRows - 1)
        val lastRow = ceil(snap(maxOf(ay, by))).toInt().coerceIn(0, spec.heightRows - 1)
        for (row in firstRow..lastRow) for (col in firstCol..lastCol) {
            val index = row * spec.width + col
            if ((mask[index / 8].toInt() and (1 shl (index % 8))) == 0) return false
        }
        return true
    }
}

internal class CoverageBudget(private var remaining: Int) {
    fun use() { require(remaining-- > 0) { "Profile coverage work cap exceeded" } }
}
