package nz.bushline.app.offline

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.offline.AreaNames
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.format.Units
import nz.bushline.shared.offline.LayerQuote
import nz.bushline.shared.tileapi.Point
import nz.bushline.shared.tileapi.TileReceipt
import nz.bushline.shared.tileapi.TileWindow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** Layers every area takes: the vector map is small and carries the names and paths. */
val REQUIRED_LAYERS = setOf("osm")

/** One quote request; [compute] is pure apart from reading its inputs. [topo] quotes the vector Topo of a frame. */
internal data class Quoting(
    val draft: AreaDraft?, val release: VerifiedRelease?, val installed: Set<String>, val names: Set<String>, val doc: DocSnapshot?,
    val packs: List<TopoPacks.Pack> = emptyList(),
    val tiles: List<TileReceipt> = emptyList(),
) {
    suspend fun measure(
        freeBytes: Long?, topo: (List<TopoPacks.Pack>, List<Point>) -> LayerQuote?, probe: TileProbe,
        estimate: QuoteUi? = compute(freeBytes, topo),
    ): QuoteUi? {
        val broad = estimate ?: return null
        val base = broad.quote ?: return broad
        val ring = broad.ring ?: return broad
        val windows = release?.indices.orEmpty().mapNotNull { index ->
            val id = index.layer.id
            if (id !in broad.selected || (base.layer(id)?.downloadBytes ?: 0L) == 0L) return@mapNotNull null
            val limit = if (id == "aerial") TileWindow.PAGED_LIMIT else 512
            val window = TileWindow.find(index, ring, limit = limit) ?: TileWindow.find(index, ring, overviewOnly = true)
            window?.takeUnless { installed.containsAll(it.archives) }?.let { index to it }
        }
        if (windows.isEmpty()) return broad
        // Let the frame settle before probing. One shared concurrency limit
        // applies to every layer, and a failed check only affects that layer.
        delay(220)
        val measured = coroutineScope {
            windows.map { (index, window) -> async {
                probe.measure(window, index) ?: if (window.tiles.size > TileWindow.LIMIT) {
                    // An older origin need only support single-tile HEAD.
                    TileWindow.find(index, ring, overviewOnly = true)?.let { probe.measure(it) }
                } else null
            } }.awaitAll().filterNotNull().filter { it.blobs.isNotEmpty() }
        }
        if (measured.isEmpty()) return broad
        // Compare exact incremental bytes, retaining any full archives needed
        // for the remaining levels. A previous area may already own those files.
        val refined = copy(tiles = measured).compute(freeBytes) { _, _ -> base.layer(TOPO_LAYER) } ?: return broad
        val better = measured.filter { set ->
            val id = set.layer.id
            (refined.quote?.layer(id)?.downloadBytes ?: Long.MAX_VALUE) < base.layer(id)!!.downloadBytes
        }
        return when (better.size) {
            0 -> broad
            measured.size -> refined
            else -> copy(tiles = better).compute(freeBytes) { _, _ -> base.layer(TOPO_LAYER) }
        }
    }

    fun compute(freeBytes: Long?, topo: (List<TopoPacks.Pack>, List<Point>) -> LayerQuote? = { _, _ -> null }): QuoteUi? {
        val d = draft ?: return null
        val r = release ?: return QuoteUi(null, emptySet(), "", "Connect to the internet to choose an area. Areas on this phone keep working.", freeBytes)
        val ring = d.ring ?: return QuoteUi(null, emptySet(), "", null, freeBytes)
        val indices = r.indices.filter { it.layer.id !in RETIRED_LAYERS }
        val offered = indices.map { it.layer.id }.toSet()
        return try {
            val probe = AreaQuotes.prepare(indices, ring, installed).withTiles(tiles)
            val topoQuote = topo(packs, ring)
            val present = probe.layers.filter { it.cells > 0 }.map { it.id }.toSet() + listOfNotNull(topoQuote?.takeIf { it.cells > 0 }?.id)
            // Layers with no cells in this frame are never taken: they would fetch only a national overview, unseen.
            val selected = ((d.layers ?: present) intersect present) + (REQUIRED_LAYERS intersect offered)
            val raster = probe.select(selected - TOPO_LAYER)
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
            QuoteUi(quote, selected, name, problem, freeBytes, ring, (quote.plan?.totalBytes ?: 0) + (withTopo?.bytes ?: 0), need, d.layers, tiles)
        } catch (_: IllegalArgumentException) {
            QuoteUi(null, emptySet(), "", "Make the frame larger", freeBytes)
        }
    }
}
