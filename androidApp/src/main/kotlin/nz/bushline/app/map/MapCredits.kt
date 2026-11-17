package nz.bushline.app.map

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Basemap
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.tileapi.CellIndex
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The part of the map the words describe: what is on screen and how far in. */
data class MapView(val bounds: BoundingBox, val zoom: Double)

/** One release layer on the credits page: its own attribution plus the sources drawing the view. */
data class LayerCredit(
    val name: String, val attribution: String, val inView: List<SourceInfo>, val total: Int, val licences: List<String>,
    /** False when the shown basemap does not draw this layer at this zoom, so "in view" means nothing. */
    val drawn: Boolean,
)

/** Credits and coverage wording, all read from the verified release and the DOC snapshot. */
object MapCredits {
    /**
     * Release layers each basemap draws, most prominent first. OSM labels sit over every basemap, and OSM
     * fills under Topo where it has no pack. Topo itself is not a release layer: see [TopoCredit].
     */
    fun layers(basemap: Basemap): List<String> = when (basemap) {
        Basemap.Topo, Basemap.Vector -> listOf("osm")
        Basemap.Aerial -> listOf("aerial", "satellite", "osm")
    }

    /** Release layers the app no longer draws or keeps. Releases still carry raster Topo50; it credits nothing. */
    val RETIRED = setOf("topo50")

    private val LABELS = mapOf("aerial" to "Aerial", "satellite" to "Satellite", "elevation" to "Elevation")
    private val SHORT = mapOf(TopoCredit.LICENSOR to "Toitū Te Whenua LINZ")

    fun index(release: VerifiedRelease?, layer: String): CellIndex? =
        if (layer in RETIRED) null else release?.indices?.firstOrNull { it.layer.id == layer }

    /** [layers] plus the elevation layer where its relief is drawn: OSM only, as Topo prints its own and photos have their own. */
    fun drawn(release: VerifiedRelease?, basemap: Basemap, relief: Boolean): List<String> {
        val dem = index(release, "elevation")?.let { DemEncoding.of(it.layer)?.drawableByMapLibre } == true
        return layers(basemap) + listOfNotNull("elevation".takeIf { relief && dem && basemap == Basemap.Vector })
    }

    /** The one-line credit under the map: who made what is on screen now, including drawn [relief]. */
    fun line(release: VerifiedRelease?, basemap: Basemap, view: MapView?, doc: DocSnapshot?, relief: Boolean = false,
        topo: List<TopoEdition> = emptyList()): String {
        val parts = drawn(release, basemap, relief).mapNotNull { id ->
            val index = index(release, id) ?: return@mapNotNull null
            val sources = (if (view != null) ReleaseSources.inView(index, view.bounds, view.zoom) else ReleaseSources.of(index.layer))
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            short(id, sources)
        }
        val topoPart = "Topo: ${SHORT.getValue(TopoCredit.LICENSOR)} ${TopoCredit.LICENCE}".takeIf { basemap == Basemap.Topo && TopoCredit.drawn(topo) }
        return (listOfNotNull(topoPart) + parts + listOfNotNull(doc?.let { "DOC" })).joinToString(" · ").ifEmpty { "No map loaded" }
    }

    private fun short(id: String, sources: List<SourceInfo>): String {
        val who = sources.flatMap { it.licensors }.distinct().map { SHORT[it] ?: it }
        val licences = sources.map { licence(it.licence) }.filter { it.startsWith("CC") }.distinct()
        val label = LABELS[id] ?: return "© " + who.joinToString(", ")
        return "$label: " + who.joinToString(", ") + licences.joinToString(", ", prefix = " ").takeIf { licences.isNotEmpty() }.orEmpty()
    }


    fun licence(id: String): String = when {
        id.startsWith("CC-") -> id.replace('-', ' ').replace(" NC", "-NC").replace(" ND", "-ND").replace(" SA", "-SA")
        id.startsWith("ODbL") -> "ODbL" + if (id.contains("Produced Work")) " produced work" else ""
        else -> id
    }

    /** Every layer of the release, those the shown basemap draws first, with the sources in view. */
    fun credits(release: VerifiedRelease, basemap: Basemap, view: MapView?, relief: Boolean = false): List<LayerCredit> {
        val order = drawn(release, basemap, relief)
        return release.indices.filter { it.layer.id !in RETIRED }.sortedBy { order.indexOf(it.layer.id).let { i -> if (i < 0) order.size else i } }.map { index ->
            val all = ReleaseSources.of(index.layer)
            val here = if (index.layer.id in order && view != null) ReleaseSources.inView(index, view.bounds, view.zoom) else null
            LayerCredit(index.layer.name, index.layer.attribution, if (all.size <= 3) all else here.orEmpty(), all.size,
                all.map { licence(it.licence) }.distinct(), drawn = here != null)
        }
    }

    /** "Dec 2024 – Mar 2025" from capture dates; one month when both fall in it. */
    fun captured(s: SourceInfo): String? {
        val f = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
        val a = s.captureStart?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val b = s.captureEnd?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return when {
            a != null && b != null && f.format(a) == f.format(b) -> f.format(a)
            a != null && b != null -> "${f.format(a)} – ${f.format(b)}"
            else -> (a ?: b)?.let(f::format)
        }
    }

    /** Source resolution as published, never the resolution it is drawn at. */
    fun resolution(m: Double): String = when {
        m >= 1 -> "${"%.0f".format(Locale.ROOT, m)} m"
        else -> "${"%.3f".format(Locale.ROOT, m).trimEnd('0')} m"
    }
}

/** The view a camera readout describes, once the map has reported what is on screen. */
fun nz.bushline.app.shell.CameraReadout.view(): MapView? = bounds?.let { MapView(it, zoom) }
