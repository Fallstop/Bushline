package nz.bushline.shared.doc

import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

data class NearbyItem(val id: String, val name: String, val isHut: Boolean, val distance: Double, val bearing: Double)

object Nearby {
    /** Closest huts and tracks to [from]; track bearing points at the track's nearest vertex. */
    fun around(from: LatLon, tracks: List<DocTrack>, huts: List<DocHut>, limit: Int = 5): List<NearbyItem> {
        val hutItems = huts.map {
            NearbyItem(it.id, it.name, true, Geodesy.distance(from, it.position), Geodesy.bearing(from, it.position))
        }
        val trackItems = tracks.map { t ->
            val nearest = t.parts.flatten().minBy { Geodesy.distance(from, it) }
            NearbyItem(t.id, t.name, false, Polyline.distanceToParts(from, t.parts), Geodesy.bearing(from, nearest))
        }
        return (hutItems + trackItems).sortedBy { it.distance }.take(limit)
    }
}
