package nz.bushline.app.shell

import nz.bushline.app.map.MapCredits
import nz.bushline.app.map.MapView
import nz.bushline.app.map.ReleaseSources
import nz.bushline.app.map.TopoCredit
import nz.bushline.app.map.TopoEdition
import nz.bushline.app.tileapi.VerifiedRelease

/**
 * The credit that stays on the map: who made what is on screen, by short name, in one line that is
 * never cut off. Licences and every source are on About Bushline, which the credit opens.
 */
object Credit {
    private val SHORT = mapOf(
        "Toitū Te Whenua Land Information New Zealand" to "LINZ",
        "Toitū Te Whenua LINZ" to "LINZ",
        "OpenStreetMap contributors" to "OpenStreetMap",
    )

    /** At most this many names are spelt out; the rest are counted. */
    const val NAMES = 3

    /** Licensors of the basemap first, then DOC, then relief shading, which is the least visible. */
    fun names(release: VerifiedRelease?, basemap: Basemap, view: MapView?, doc: Boolean, relief: Boolean,
        topo: List<TopoEdition> = emptyList()): List<String> {
        val drawn = MapCredits.drawn(release, basemap, relief)
        val topoBy = listOfNotNull(SHORT[TopoCredit.LICENSOR].takeIf { basemap == Basemap.Topo && TopoCredit.drawn(topo) })
        fun of(ids: List<String>) = ids.flatMap { id ->
            val index = MapCredits.index(release, id) ?: return@flatMap emptyList()
            val sources = if (view != null) ReleaseSources.inView(index, view.bounds, view.zoom) else ReleaseSources.of(index.layer)
            sources.orEmpty().flatMap { it.licensors }.map { SHORT[it] ?: it }
        }
        val country = if (release == null && (view == null || view.zoom < nz.bushline.app.tileapi.CountryOverview.HIDE_AT))
            listOf("OpenStreetMap") else emptyList()
        return (topoBy + country + of(drawn - "elevation") + listOfNotNull("DOC".takeIf { doc }) + of(drawn.filter { it == "elevation" })).distinct()
    }

    /** "© LINZ, OpenStreetMap, DOC and 2 more". */
    fun line(names: List<String>): String = when {
        names.isEmpty() -> "Map data"
        names.size <= NAMES -> "© " + names.joinToString(", ")
        else -> "© " + names.take(NAMES).joinToString(", ") + " and ${names.size - NAMES} more"
    }
}
