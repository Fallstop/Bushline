package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** [Walk] is a walk from DOC's guide, found by search; [near] lists only the snapshot's own kinds. */
enum class DocKind(val label: String) { Track("Track"), Hut("Hut"), Campsite("Campsite"), Walk("Walk") }

/** A DOC thing near somewhere; a track's bearing is to the closest point on the line. */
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
    if (limit <= 0) return emptyList()
    val matches = ArrayList<DocNear>()
    fun addPoints(points: List<DocHut>, kind: DocKind) {
        for (p in points) {
            val pos = p.position
            if (kotlin.math.abs(pos.lat - from.lat) > degrees || !match(p.name)) continue
            val d = Geodesy.distance(from, pos)
            if (d <= withinMetres) matches.add(DocNear(p.id, p.name, kind, d, Geodesy.bearing(from, pos), pos))
        }
    }
    addPoints(huts, DocKind.Hut)
    addPoints(campsites, DocKind.Campsite)
    for (track in tracks) {
        val b = track.bounds ?: continue
        if (from.lat !in b.south - degrees..b.north + degrees || from.lon !in b.west - degrees..b.east + degrees || !match(track.name)) continue
        val q = Polyline.projectParts(from, track.parts) ?: continue
        if (q.distance <= withinMetres) matches.add(DocNear(track.id, track.name, DocKind.Track,
            q.distance, Geodesy.bearing(from, q.at), q.at))
    }
    matches.sortBy { it.distance }
    return matches.take(limit)
}
