package nz.bushline.spike.terrain.overlay

/** Canonical renderer-independent geometry: decimal degrees, WGS84 latitude/longitude. */
data class GeoPoint(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0) { "latitude $latitude out of range" }
        require(longitude in -180.0..180.0) { "longitude $longitude out of range" }
    }
}

data class GeoRoute(val id: String, val name: String, val points: List<GeoPoint>) {
    init { require(points.size >= 2) { "Route $id needs at least two points" } }
}

data class GeoPoi(val id: String, val name: String, val point: GeoPoint)
