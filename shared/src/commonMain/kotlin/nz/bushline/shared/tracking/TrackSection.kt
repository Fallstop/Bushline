package nz.bushline.shared.tracking

import kotlinx.serialization.Serializable
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import kotlin.math.*

@Serializable
data class TrackVertex(val latitude: Double, val longitude: Double, val elevation: Height? = null) {
    init { require(latitude in -90.0..90.0 && longitude in -180.0..180.0) }
    val point: LatLon get() = LatLon(latitude, longitude)
}

@Serializable
enum class TravelDirection { FORWARD, REVERSE }

/** One independently continuous source part. Never flatten multipart input into this type. */
@Serializable
data class SectionDefinition(
    val routeId: String,
    val revision: String,
    val partId: String,
    val vertices: List<TrackVertex>,
    val startMetres: Double,
    val endMetres: Double,
    val direction: TravelDirection = TravelDirection.FORWARD,
)

class TrackSection(definition: SectionDefinition) {
    private val saved = definition.copy(vertices = definition.vertices.toList())
    val definition: SectionDefinition get() = saved.copy(vertices = saved.vertices.toList())
    internal val vertices = saved.vertices.toTypedArray()
    internal val distances = Polyline.cumulative(vertices.map { it.point })
    val startMetres = saved.startMetres
    val endMetres = saved.endMetres
    val lengthMetres get() = endMetres - startMetres
    val direction = saved.direction
    init {
        require(saved.routeId.isNotBlank() && saved.revision.isNotBlank() && saved.partId.isNotBlank())
        require(vertices.isNotEmpty())
        require(vertices.all { abs(it.latitude) < 85 }) { "Local hiking projection excludes polar tracks" }
        require(vertices.asList().zipWithNext().all { Geodesy.distance(it.first.point, it.second.point) <= 20_000 }) {
            "Densify segments longer than 20 km before tracking"
        }
        require(startMetres.isFinite() && endMetres.isFinite() &&
            startMetres >= 0 && endMetres >= startMetres && endMetres <= distances.last())
    }
    fun travelledAt(originalDistance: Double): Double =
        if (direction == TravelDirection.FORWARD) originalDistance - startMetres else endMetres - originalDistance
}

data class LocalPoint(val east: Double, val north: Double)

/** Local equirectangular coordinates, with longitude wrapped around the origin. */
class LocalProjection(private val origin: LatLon) {
    private val scale = cos(Geodesy.toRadians(origin.lat))
    init { require(abs(origin.lat) < 85) }
    fun project(p: LatLon) = LocalPoint(
        Geodesy.toRadians(wrap(p.lon - origin.lon)) * Geodesy.EARTH_RADIUS_M * scale,
        Geodesy.toRadians(p.lat - origin.lat) * Geodesy.EARTH_RADIUS_M,
    )
    fun unproject(p: LocalPoint) = LatLon(
        origin.lat + Geodesy.toDegrees(p.north / Geodesy.EARTH_RADIUS_M),
        wrap(origin.lon + Geodesy.toDegrees(p.east / (Geodesy.EARTH_RADIUS_M * scale))),
    )
    private fun wrap(v: Double) = ((v + 180) % 360 + 360) % 360 - 180
}
