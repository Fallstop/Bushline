package nz.bushline.app.search

import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.DocKind
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.search.NamedPlace
import nz.bushline.shared.search.searchKey

enum class SearchScope(val label: String) {
    All("All"), Huts("Huts"), Camps("Campsites"), Tracks("Tracks"), Places("Places")
}

data class SearchHit(
    val name: String, val at: LatLon, val distance: Double, val rank: Int,
    val id: String? = null, val kind: DocKind? = null, val place: NamedPlace? = null,
    val detail: String? = null, val closed: Boolean = false,
)

/**
 * Built only when a sheet needs results. Ranking and geodesy run on a worker. A search in a plan
 * only offers point features, so choosing a result cannot silently add an arbitrary end of a track.
 */
class MapSearch(doc: DocSnapshot?, guide: DocGuide?) {
    private class Item(
        val id: String, val name: String, val kind: DocKind, val at: LatLon?,
        val track: DocTrack? = null, val detail: String? = null, val closed: Boolean = false,
    ) {
        val key = searchKey(name)
    }

    private val items = buildList {
        doc?.huts?.forEach { add(Item(it.id, it.name, DocKind.Hut, it.position, closed = closed(it.userStatus))) }
        doc?.campsites?.forEach { add(Item(it.id, it.name, DocKind.Campsite, it.position, closed = closed(it.userStatus))) }
        doc?.tracks?.forEach { add(Item(it.id, it.name, DocKind.Track, null, it, it.category, closed(it.userStatus))) }
        guide?.walks?.forEach { w -> w.at?.let { add(Item(w.id, w.name, DocKind.Walk, it, detail = w.difficulty)) } }
    }

    fun find(
        query: String, centre: LatLon, scope: SearchScope, places: PlaceCatalog?,
        pointsOnly: Boolean = false, limit: Int = 16,
    ): List<SearchHit> {
        val q = searchKey(query)
        val nearby = query.isBlank()
        if (limit <= 0 || (!nearby && q.isEmpty())) return emptyList()
        val hits = ArrayList<SearchHit>(limit)
        fun offer(hit: SearchHit) {
            val pos = hits.binarySearch(hit, ORDER).let { if (it < 0) -it - 1 else it }
            if (pos >= limit) return
            if (hits.size == limit) hits.removeAt(limit - 1)
            hits.add(pos, hit)
        }
        if (places != null && (scope == SearchScope.Places || scope == SearchScope.All)) {
            val names = if (nearby) places.index.nearby(centre, 20_000.0, if (scope == SearchScope.All) minOf(3, limit) else limit)
                else places.index.search(query, centre, limit)
            names.forEach { h ->
                offer(SearchHit(h.place.name, h.place.at, h.distance, h.rank, place = h.place))
            }
        }
        if (scope == SearchScope.Places) return hits
        for (item in items) {
            if (pointsOnly && (item.kind == DocKind.Track || item.kind == DocKind.Walk)) continue
            if (scope == SearchScope.Huts && item.kind != DocKind.Hut ||
                scope == SearchScope.Camps && item.kind != DocKind.Campsite ||
                scope == SearchScope.Tracks && item.kind != DocKind.Track && item.kind != DocKind.Walk) continue
            val rank = if (nearby) 0 else when (val start = item.key.indexOf(q)) {
                -1 -> continue
                0 -> if (item.key.length == q.length) 0 else 2
                else -> if (item.key[start - 1] == ' ') 4 else 6
            }
            if (places != null && item.at != null && (item.kind == DocKind.Hut || item.kind == DocKind.Campsite)) {
                val duplicate = hits.indexOfFirst { h -> h.place != null && kotlin.math.abs(h.at.lat - item.at.lat) < .0014 &&
                    Geodesy.distance(h.at, item.at) < 150 && searchKey(h.name) == item.key }
                if (duplicate >= 0) {
                    val match = hits.removeAt(duplicate)
                    offer(SearchHit(item.name, item.at, Geodesy.distance(centre, item.at), minOf(rank, match.rank),
                        item.id, item.kind, detail = item.detail, closed = item.closed))
                    continue
                }
            }
            val tail = hits.lastOrNull()?.takeIf { hits.size == limit }
            if (tail != null && tail.rank < rank) continue
            val cutoff = if (tail != null && tail.rank == rank) tail.distance else Double.POSITIVE_INFINITY
            val p: LatLon
            val distance: Double
            if (item.track == null) {
                p = item.at ?: continue
                distance = Geodesy.distance(centre, p)
            } else {
                val track = item.track
                // Skip distant polylines. A degree of longitude is at least 55 km throughout NZ.
                if (cutoff.isFinite()) {
                    val b = track.bounds ?: continue
                    val margin = cutoff / 54_000
                    if (centre.lat !in b.south - margin..b.north + margin ||
                        centre.lon !in b.west - margin..b.east + margin) continue
                }
                val nearest = Polyline.projectParts(centre, track.parts) ?: continue
                distance = nearest.distance
                p = nearest.at
            }
            if (distance <= cutoff) offer(SearchHit(item.name, p, distance, rank, item.id, item.kind,
                detail = item.detail, closed = item.closed))
        }
        return hits
    }

    private companion object {
        fun closed(s: String?) = s.equals("CLSD", true) || s.equals("CLOSED", true)
        // Prefer the page with facilities and alerts when the Gazetteer names the same hut.
        val ORDER = compareBy<SearchHit>({ it.rank }, { it.distance }, { it.kind == null }, { it.name })
    }
}
