package nz.bushline.app.map

import nz.bushline.app.shell.Basemap
import nz.bushline.app.tileapi.VerifiedRelease
import java.text.NumberFormat
import java.util.Locale

/** What a basemap covers and what draws the view now, for the Layers page. Null lines are left out. */
data class BasemapFacts(val coverage: String?, val here: String?)

object LayerFacts {
    private fun n(v: Number) = NumberFormat.getIntegerInstance(Locale.UK).format(v)

    fun of(release: VerifiedRelease?, basemap: Basemap, view: MapView?): BasemapFacts {
        release ?: return BasemapFacts("No map data on this phone yet.", null)
        return when (basemap) {
            Basemap.Topo -> topo(release, view)
            Basemap.Vector -> osm(release)
            Basemap.Aerial -> aerial(release, view)
        }
    }

    private fun topo(release: VerifiedRelease, view: MapView?): BasemapFacts {
        val index = MapCredits.index(release, "topo50") ?: return BasemapFacts("Topo50 is not in this map release.", null)
        val sheets = ReleaseSources.of(index.layer)
        val coverage = "${n(sheets.size)} NZ Topo50 sheets, 1:50,000 · from zoom ${index.layer.minZoom}"
        view ?: return BasemapFacts(coverage, null)
        val here = ReleaseSources.inView(index, view.bounds, view.zoom)
        return BasemapFacts(coverage, when {
            here == null -> "Zoomed out: OpenStreetMap until Topo50 starts"
            here.isEmpty() -> "No Topo50 sheet here"
            here.size <= 2 -> "In view: " + here.joinToString(", ") { sheetName(it) }
            else -> "In view: ${here.size} sheets"
        })
    }

    /** "BQ25 Tākaka · v1-06" from "NZ Topo50 BQ25 - Tākaka" and its edition. */
    fun sheetName(s: SourceInfo) = s.title.removePrefix("NZ Topo50 ").replace(" - ", " ") + (s.edition?.let { " · $it" } ?: "")

    private fun osm(release: VerifiedRelease): BasemapFacts {
        val index = MapCredits.index(release, "osm") ?: return BasemapFacts("OpenStreetMap is not in this map release.", null)
        val date = ReleaseSources.of(index.layer).firstOrNull { it.id == "osm" }?.sourceDate?.take(10)?.let(::day)
        // Bounds stop at the antimeridian, so a layer for the main islands leaves the Chathams (176.5° W) out.
        val b = index.layer.bounds
        val chathams = -176.5 in b.west..b.east && -44.0 in b.south..b.north
        return BasemapFacts("OpenStreetMap" + (date?.let { " as of $it" } ?: "") +
            if (chathams) " · whole country" else " · main and nearby islands, not the Chathams", null)
    }

    private fun aerial(release: VerifiedRelease, view: MapView?): BasemapFacts {
        val index = MapCredits.index(release, "aerial")
        val satellite = MapCredits.index(release, "satellite")?.let { ReleaseSources.of(it.layer).firstOrNull() }
        val base = satellite?.let { s ->
            listOfNotNull(s.resolutionMetres?.let { "${MapCredits.resolution(it)} satellite" } ?: "Satellite", MapCredits.captured(s)).joinToString(", ")
        }
        if (index == null) return BasemapFacts(base?.let { "$it · aerial photos are not in this map release" }, null)
        val km2 = index.cells.sumOf { ReleaseSources.cellAreaKm2(index.layer.cellZoom, it.y) }
        val coverage = "Aerial photos in ${n(index.cells.size)} map cells (up to ${n(Math.round(km2 / 100) * 100)} km²) from " +
            "${n(ReleaseSources.of(index.layer).size)} surveys" + (base?.let { "; $it elsewhere" } ?: "")
        view ?: return BasemapFacts(coverage, null)
        val here = ReleaseSources.inView(index, view.bounds, view.zoom)
        return BasemapFacts(coverage, when {
            here == null -> (base?.let { "Here: $it. " } ?: "") + "Zoom in for aerial photos"
            here.isEmpty() -> (base?.let { "Here: $it. " } ?: "") + "No aerial photos here yet"
            here.size == 1 -> "In view: " + survey(here.single())
            else -> "In view: ${here.size} surveys" + here.mapNotNull { it.resolutionMetres }.distinct().sorted().let { r ->
                when (r.size) { 0 -> ""; 1 -> ", ${MapCredits.resolution(r[0])} source"; else -> ", ${MapCredits.resolution(r.first())}–${MapCredits.resolution(r.last())} sources" }
            }
        })
    }

    fun survey(s: SourceInfo) = listOfNotNull(s.title, s.resolutionMetres?.let { "${MapCredits.resolution(it)} source" }, MapCredits.captured(s))
        .joinToString(" · ")

    private fun day(iso: String) = runCatching {
        java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(java.time.LocalDate.parse(iso))
    }.getOrNull()
}
