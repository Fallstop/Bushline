package nz.bushline.app.offline

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.offline.AreaNames
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.format.Units
import nz.bushline.shared.offline.LayerQuote
import nz.bushline.shared.tileapi.Point

/** Layers every area takes: the vector map is small and carries the names and paths. */
val REQUIRED_LAYERS = setOf("osm")

/** One quote request; [compute] is pure apart from reading its inputs. [topo] quotes the vector Topo of a frame. */
internal data class Quoting(
    val draft: AreaDraft?, val release: VerifiedRelease?, val installed: Set<String>, val names: Set<String>, val doc: DocSnapshot?,
    val packs: List<TopoPacks.Pack> = emptyList(),
) {
    fun compute(freeBytes: Long?, topo: (List<TopoPacks.Pack>, List<Point>) -> LayerQuote? = { _, _ -> null }): QuoteUi? {
        val d = draft ?: return null
        val r = release ?: return QuoteUi(null, emptySet(), "", "Connect to the internet to choose an area. Areas on this phone keep working.", freeBytes)
        val ring = d.ring ?: return QuoteUi(null, emptySet(), "", null, freeBytes)
        val indices = r.indices.filter { it.layer.id !in RETIRED_LAYERS }
        val offered = indices.map { it.layer.id }.toSet()
        return try {
            val probe = AreaQuotes.quote(indices, ring, offered, installed)
            val topoQuote = topo(packs, ring)
            val present = probe.layers.filter { it.cells > 0 }.map { it.id }.toSet() + listOfNotNull(topoQuote?.takeIf { it.cells > 0 }?.id)
            // Layers with no cells in this frame are never taken: they would fetch only a national overview, unseen.
            val selected = ((d.layers ?: present) intersect present) + (REQUIRED_LAYERS intersect offered)
            val raster = if (selected - TOPO_LAYER == offered) probe else AreaQuotes.quote(indices, ring, selected - TOPO_LAYER, installed)
            val quote = raster.copy(layers = raster.layers + listOfNotNull(topoQuote), selected = selected)
            val withTopo = topoQuote?.takeIf { TOPO_LAYER in selected }
            // The raster Topo50's sheet titles still name areas: they are metadata, never drawn or downloaded.
            val sheets = r.indices.firstOrNull { it.layer.id == "topo50" }?.let { i -> AreaQuotes.sources(i.layer).associate { it.id to it.title } }.orEmpty()
            val name = AreaNames.suggest(ring, sheets, doc?.tracks.orEmpty(), names)
            val need = (quote.plan?.downloadBytes ?: 0) + (withTopo?.downloadBytes ?: 0)
            val problem = when {
                quote.plan == null -> "Choose at least one layer"
                freeBytes != null && need > freeBytes -> "Needs ${Units.bytes(need)}, but only ${Units.bytes(freeBytes)} is free. Turn off a layer, make the frame smaller, or free up space on the phone."
                else -> null
            }
            QuoteUi(quote, selected, name, problem, freeBytes, ring, (quote.plan?.totalBytes ?: 0) + (withTopo?.bytes ?: 0), need)
        } catch (_: IllegalArgumentException) {
            QuoteUi(null, emptySet(), "", "Make the frame larger", freeBytes)
        }
    }
}
