package nz.bushline.shared.tracking

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import kotlin.math.*

@Serializable
data class TrackVertex(val latitude: Double, val longitude: Double, val elevation: Height? = null) {
    init { require(latitude in -90.0..90.0 && longitude in -180.0..180.0) }
    val point: LatLon get() = LatLon(latitude, longitude)
}

@Serializable
enum class TravelDirection { FORWARD, REVERSE }

/** A marked interval of the original line, measured from its recorded start in either direction. */
@Serializable
data class SectionMark(val start: Double, val end: Double, val straight: Boolean, val closed: Boolean)

/** Retain the specific visit to this vertex. The same point can occur several times on a loop. */
@Serializable
data class SectionPoint(val vertex: Int, val metres: Double, val name: String)

/** One independently continuous source part. Never flatten multipart input into this type. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SectionDefinition(
    val routeId: String,
    val revision: String,
    val partId: String,
    val vertices: List<TrackVertex>,
    val startMetres: Double,
    val endMetres: Double,
    val direction: TravelDirection = TravelDirection.FORWARD,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val marks: List<SectionMark> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val points: List<SectionPoint> = emptyList(),
) {
    /** Positive metres from the departure end, on the selected stretch, in walking order. */
    fun travelledAt(originalDistance: Double): Double =
        if (direction == TravelDirection.FORWARD) originalDistance - startMetres else endMetres - originalDistance

    /** Find the next named control strictly ahead. Bound the search to this stretch even after reversing. */
    fun nextPoint(travelled: Double): SectionPoint? {
        if (points.isEmpty() || travelled !in 0.0..(endMetres - startMetres)) return null
        var low = 0
        var high = points.size
        val reverse = direction == TravelDirection.REVERSE
        while (low < high) {
            val mid = (low + high) ushr 1
            val ahead = travelledAt(points[mid].metres) > travelled
            if (ahead == reverse) low = mid + 1 else high = mid
        }
        val point = points.getOrNull(if (reverse) low - 1 else low) ?: return null
        return point.takeIf { it.metres in startMetres..endMetres }
    }
}

class TrackSection(definition: SectionDefinition) {
    private fun SectionDefinition.snapshot() = copy(vertices = vertices.toList(), marks = marks.toList(), points = points.toList())
    private val saved = definition.snapshot()
    val definition: SectionDefinition get() = saved.snapshot()
    internal val vertices = saved.vertices.toTypedArray()
    internal val distances = DoubleArray(vertices.size)
    val startMetres = saved.startMetres
    val endMetres = saved.endMetres
    val lengthMetres get() = endMetres - startMetres
    val direction = saved.direction
    init {
        require(saved.routeId.isNotBlank() && saved.revision.isNotBlank() && saved.partId.isNotBlank())
        require(vertices.isNotEmpty())
        require(vertices.all { abs(it.latitude) < 85 }) { "Local hiking projection excludes polar tracks" }
        var prev = vertices.first().point
        for (i in 1 until vertices.size) {
            val point = vertices[i].point
            val length = Geodesy.distance(prev, point)
            require(length <= 20_000) { "Densify segments longer than 20 km before tracking" }
            distances[i] = distances[i-1] + length
            prev = point
        }
        require(startMetres.isFinite() && endMetres.isFinite() &&
            startMetres >= 0 && endMetres >= startMetres && endMetres <= distances.last())
        var end = 0.0
        for (mark in saved.marks) {
            require(mark.start >= end && mark.end > mark.start && mark.end <= distances.last())
            end = mark.end
        }
        var previous = -1
        for (point in saved.points) {
            require(point.vertex > previous && point.vertex in distances.indices && point.name.isNotBlank())
            require(abs(distances[point.vertex] - point.metres) <= 0.001)
            previous = point.vertex
        }
    }
    fun travelledAt(originalDistance: Double): Double = saved.travelledAt(originalDistance)
}

data class LocalPoint(val east: Double, val north: Double)

/** Local equirectangular coordinates, with longitude wrapped around the origin. */
class LocalProjection(private val origin: LatLon) {
    private val scale = cos(Geodesy.toRadians(origin.lat))
    init { require(abs(origin.lat) < 85) }
    fun project(p: LatLon) = LocalPoint(east(p.lon - origin.lon, scale), north(p.lat - origin.lat))
    fun unproject(p: LocalPoint) = LatLon(
        origin.lat + Geodesy.toDegrees(p.north / Geodesy.EARTH_RADIUS_M),
        wrap(origin.lon + Geodesy.toDegrees(p.east / (Geodesy.EARTH_RADIUS_M * scale))),
    )
    internal companion object {
        private fun wrap(v: Double) = ((v + 180) % 360 + 360) % 360 - 180
        private fun north(delta: Double) = Geodesy.toRadians(delta) * Geodesy.EARTH_RADIUS_M
        private fun east(delta: Double, scale: Double) = north(wrap(delta)) * scale

        /** Same tangent plane as project(), without materialising three points per segment. */
        fun fraction(a: TrackVertex, b: TrackVertex, fix: PositionFix): Double {
            val scale = cos(Geodesy.toRadians(a.latitude))
            val dx = east(b.longitude - a.longitude, scale)
            val dy = north(b.latitude - a.latitude)
            val px = east(fix.longitude - a.longitude, scale)
            val py = north(fix.latitude - a.latitude)
            return (px * dx + py * dy) / (dx * dx + dy * dy)
        }
    }
}
