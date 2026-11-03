package nz.bushline.shared.offline

import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.tileapi.Point
import kotlin.math.floor

/** A default name from what is in the area: a DOC track, else the Topo50 sheet under it. */
object AreaNames {
    private const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"

    /** LINZ's sheet grid: 24 × 36 km in NZTM, columns east from 988,000 E, rows south from 6,810,000 N. */
    fun sheetCode(p: LatLon): String? {
        val n = Nztm.forward(p)
        val col = floor((n.easting - 988_000) / 24_000).toInt()
        val row = floor((6_810_000 - n.northing) / 36_000).toInt()
        if (col !in 0..99 || row !in 0 until LETTERS.length * LETTERS.length) return null
        return "${LETTERS[row / LETTERS.length]}${LETTERS[row % LETTERS.length]}${col.toString().padStart(2, '0')}"
    }

    /** [sheets] maps Topo50 source ids (e.g. "BN25", "BP26ptBP27") to titles such as "NZ Topo50 BN25 - Tōtaranui". */
    fun sheetName(p: LatLon, sheets: Map<String, String>): String? {
        val code = sheetCode(p) ?: return null
        val title = sheets.entries.firstOrNull { it.key.contains(code) }?.value ?: return null
        return title.substringAfter(" - ", "").trim().ifEmpty { null }
    }

    fun suggest(ring: List<Point>, sheets: Map<String, String>, tracks: List<DocTrack> = emptyList(), taken: Set<String> = emptySet()): String {
        val base = trackName(ring, tracks)
            ?: (listOf(AreaGeometry.centroid(ring)) + ring.map { LatLon(it.lat, it.lon) }).firstNotNullOfOrNull { sheetName(it, sheets) }
            ?: AreaGeometry.centroid(ring).let { "Area at ${Units.latLon(it.lat, it.lon).replace("  ", " ")}" }
        if (base !in taken) return base
        return (2..999).asSequence().map { "$base $it" }.first { it !in taken }
    }

    /** The track with the most of its line inside, if at least half of it is inside. */
    private fun trackName(ring: List<Point>, tracks: List<DocTrack>): String? {
        val box = BoundingBox(ring.minOf { it.lon }, ring.minOf { it.lat }, ring.maxOf { it.lon }, ring.maxOf { it.lat })
        return tracks.filter { t -> t.bounds?.intersects(box) == true }.let { near -> named(ring, near) }
    }

    private fun named(ring: List<Point>, tracks: List<DocTrack>): String? = tracks.mapNotNull { t ->
        val points = t.parts.flatten()
        if (points.isEmpty()) return@mapNotNull null
        val inside = points.count { AreaGeometry.contains(ring, it) }
        if (inside * 2 >= points.size && inside > 0) t.name to inside else null
    }.maxByOrNull { it.second }?.first?.takeIf { it.isNotBlank() }
}
