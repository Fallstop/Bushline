package nz.bushline.app.offline

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.offline.AreaNames
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.format.Units

/** Layers every area takes: the vector map is small and carries the names and paths. */
val REQUIRED_LAYERS = setOf("osm")

/** One quote request; [compute] is pure apart from reading its inputs. */
internal data class Quoting(
    val draft: AreaDraft?, val release: VerifiedRelease?, val installed: Set<String>, val names: Set<String>, val doc: DocSnapshot?,
) {
    fun compute(freeBytes: Long?): QuoteUi? {
        val d = draft ?: return null
        val r = release ?: return QuoteUi(null, emptySet(), "", "Connect to the internet to choose an area. Areas on this phone keep working.", freeBytes)
        val ring = d.ring ?: return QuoteUi(null, emptySet(), "", null, freeBytes)
        val offered = r.indices.map { it.layer.id }.toSet()
        return try {
            val probe = AreaQuotes.quote(r.indices, ring, offered, installed)
            // By default take everything the area has; layers with no cells here are left off.
            val present = probe.layers.filter { it.cells > 0 }.map { it.id }.toSet()
            // A chosen layer with no cells in this frame would fetch only its national overview, unseen.
            val selected = ((d.layers ?: present) intersect present) + (REQUIRED_LAYERS intersect offered)
            val quote = if (selected == offered) probe else AreaQuotes.quote(r.indices, ring, selected, installed)
            val sheets = r.indices.firstOrNull { it.layer.id == "topo50" }?.let { i -> AreaQuotes.sources(i.layer).associate { it.id to it.title } }.orEmpty()
            // Demo DOC data must not name real downloads.
            val name = AreaNames.suggest(ring, sheets, doc?.takeIf { !it.demo }?.tracks.orEmpty(), names)
            val need = quote.plan?.downloadBytes ?: 0
            val problem = when {
                quote.plan == null -> "Choose at least one layer"
                freeBytes != null && need > freeBytes -> "Needs ${Units.bytes(need)}, but only ${Units.bytes(freeBytes)} is free"
                else -> null
            }
            QuoteUi(quote, selected, name, problem, freeBytes, ring)
        } catch (_: IllegalArgumentException) {
            QuoteUi(null, emptySet(), "", "Make the frame larger", freeBytes)
        }
    }
}
