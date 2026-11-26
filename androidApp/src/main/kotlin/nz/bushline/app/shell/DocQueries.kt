package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** [Walk] is a walk from DOC's guide, found by search; [near] lists only the snapshot's own kinds. */
enum class DocKind(val label: String) { Track("Track"), Hut("Hut"), Campsite("Campsite"), Walk("Walk") }

/** A DOC thing near somewhere; the bearing points at a track's nearest vertex. */
data class DocNear(val id: String, val name: String, val kind: DocKind, val distance: Double, val bearing: Double, val at: LatLon)

fun DocSnapshot.track(id: String): DocTrack? = tracks.firstOrNull { it.id == id }
fun DocSnapshot.trackByAsset(assetId: String): DocTrack? = tracks.firstOrNull { it.assetId == assetId }

/** Huts and campsites share one page; both are named DOC points. */
fun DocSnapshot.point(id: String): DocHut? = huts.firstOrNull { it.id == id } ?: campsites.firstOrNull { it.id == id }
fun DocSnapshot.pointByAsset(assetId: String): DocHut? = huts.firstOrNull { it.assetId == assetId } ?: campsites.firstOrNull { it.assetId == assetId }
fun DocSnapshot.isCampsite(p: DocHut): Boolean = campsites.any { it.id == p.id }

/**
 * The closest DOC things to [from], within [withinMetres]. Tracks whose bounds are clearly further
 * away are skipped before measuring, so national data stays cheap enough for a page.
 */
fun DocSnapshot.near(from: LatLon, withinMetres: Double, limit: Int, match: (String) -> Boolean = { true }): List<DocNear> {
    val degrees = withinMetres / 111_000.0 / kotlin.math.cos(Math.toRadians(from.lat)).coerceAtLeast(0.2)
    val points = huts.map { it to DocKind.Hut } + campsites.map { it to DocKind.Campsite }
    val pointItems = points.filter { (p, _) -> match(p.name) }.mapNotNull { (p, kind) ->
        val d = Geodesy.distance(from, p.position)
        if (d > withinMetres) null else DocNear(p.id, p.name, kind, d, Geodesy.bearing(from, p.position), p.position)
    }
    val trackItems = tracks.filter { t -> match(t.name) && t.bounds?.expandedBy(degrees)?.contains(from) != false }.mapNotNull { t ->
        Polyline.distanceToParts(from, t.parts).takeIf { it <= withinMetres }?.let { t to it }
    }
    // Only the tracks that make the list need their nearest vertex for a bearing.
    val tracksKept = trackItems.sortedBy { it.second }.take(limit).map { (t, d) ->
        val nearest = t.parts.flatten().minBy { Geodesy.distance(from, it) }
        DocNear(t.id, t.name, DocKind.Track, d, Geodesy.bearing(from, nearest), nearest)
    }
    return (pointItems + tracksKept).sortedBy { it.distance }.take(limit)
}
