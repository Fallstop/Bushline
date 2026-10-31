package nz.bushline.spike.terrain.elevation

/**
 * Regular geographic height grid. Posts sit exactly on the sector edges; row 0 is the southern edge and column 0
 * the western edge, matching WorldWind's `getElevationGrid` layout. Heights are metres in the convention named by
 * [provenance]; `NaN` marks missing data, which is never interpolated across.
 */
class HeightGrid(
    val minLatitude: Double,
    val minLongitude: Double,
    val deltaLatitude: Double,
    val deltaLongitude: Double,
    val columns: Int,
    val rows: Int,
    private val heights: FloatArray,
    val provenance: ElevationProvenance,
) {
    init {
        require(columns >= 2 && rows >= 2) { "Grid needs at least 2x2 posts" }
        require(heights.size == columns * rows) { "Expected ${columns * rows} heights, got ${heights.size}" }
        require(deltaLatitude > 0 && deltaLongitude > 0) { "Grid extent must be positive" }
        require(minLongitude >= -180.0 && minLongitude + deltaLongitude <= 180.0) {
            "Antimeridian-crossing grids must be split before use"
        }
    }

    val maxLatitude get() = minLatitude + deltaLatitude
    val maxLongitude get() = minLongitude + deltaLongitude
    val latitudeSpacing get() = deltaLatitude / (rows - 1)
    val longitudeSpacing get() = deltaLongitude / (columns - 1)

    /** Finite (min, max) over valid posts, or null when the grid has no valid data. */
    val validRange: Pair<Float, Float>? by lazy {
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        for (h in heights) if (!h.isNaN()) { if (h < min) min = h; if (h > max) max = h }
        if (min <= max) min to max else null
    }

    fun postLatitude(row: Int) = if (row == rows - 1) maxLatitude else minLatitude + row * latitudeSpacing
    fun postLongitude(column: Int) = if (column == columns - 1) maxLongitude else minLongitude + column * longitudeSpacing
    fun post(row: Int, column: Int): Float = heights[row * columns + column]

    fun contains(latitude: Double, longitude: Double) =
        latitude in minLatitude..maxLatitude && longitude in minLongitude..maxLongitude

    /**
     * Bilinear height at a location, or null outside the grid or when a post carrying non-zero weight is missing.
     * Refusing partial cells keeps holes from acquiring invented slopes; a valid post on a hole border still answers.
     */
    fun sample(latitude: Double, longitude: Double): Float? {
        if (!contains(latitude, longitude)) return null
        val t = snap((latitude - minLatitude) / latitudeSpacing)
        val s = snap((longitude - minLongitude) / longitudeSpacing)
        val r0 = t.toInt().coerceAtMost(rows - 2)
        val c0 = s.toInt().coerceAtMost(columns - 2)
        val tf = (t - r0).toFloat()
        val sf = (s - c0).toFloat()
        val sum = weighted(r0, c0, (1 - sf) * (1 - tf)) + weighted(r0, c0 + 1, sf * (1 - tf)) +
            weighted(r0 + 1, c0, (1 - sf) * tf) + weighted(r0 + 1, c0 + 1, sf * tf)
        return if (sum.isNaN()) null else sum
    }

    /** A zero-weight post contributes nothing even when missing; a weighted missing post poisons the sum. */
    private fun weighted(row: Int, column: Int, weight: Float) = if (weight == 0f) 0f else post(row, column) * weight

    /** Absorbs floating-point drift so a query on a post resolves to that post alone. */
    private fun snap(index: Double): Double {
        val nearest = Math.rint(index)
        return if (kotlin.math.abs(index - nearest) < POST_SNAP) nearest else index
    }

    private companion object {
        const val POST_SNAP = 1e-6
    }
}
