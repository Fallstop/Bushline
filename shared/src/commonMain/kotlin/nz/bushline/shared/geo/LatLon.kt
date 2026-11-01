package nz.bushline.shared.geo

/** WGS84 position in decimal degrees; elevation in metres when the source supplies one. */
data class LatLon(val lat: Double, val lon: Double, val ele: Double? = null) {
    init {
        require(lat in -90.0..90.0) { "Latitude out of range: $lat" }
        require(lon in -180.0..180.0) { "Longitude out of range: $lon" }
    }
}

data class BoundingBox(val west: Double, val south: Double, val east: Double, val north: Double) {
    init {
        require(west <= east && south <= north) { "Inverted bounds: $this" }
    }

    val center: LatLon get() = LatLon((south + north) / 2, (west + east) / 2)

    operator fun contains(p: LatLon): Boolean = p.lat in south..north && p.lon in west..east

    fun expandedBy(degrees: Double) = BoundingBox(
        (west - degrees).coerceAtLeast(-180.0), (south - degrees).coerceAtLeast(-90.0),
        (east + degrees).coerceAtMost(180.0), (north + degrees).coerceAtMost(90.0),
    )

    fun intersects(other: BoundingBox): Boolean =
        west <= other.east && other.west <= east && south <= other.north && other.south <= north

    companion object {
        /** GeoJSON order: [west, south, east, north]. */
        fun of(values: List<Double>): BoundingBox {
            require(values.size == 4) { "Expected 4 bbox values, got ${values.size}" }
            return BoundingBox(values[0], values[1], values[2], values[3])
        }

        fun around(points: Iterable<LatLon>): BoundingBox? {
            val list = points.toList().ifEmpty { return null }
            return BoundingBox(list.minOf { it.lon }, list.minOf { it.lat }, list.maxOf { it.lon }, list.maxOf { it.lat })
        }
    }
}
