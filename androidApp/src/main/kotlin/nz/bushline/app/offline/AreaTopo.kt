package nz.bushline.app.offline

import nz.bushline.app.topo.TopoIndex
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import nz.bushline.shared.offline.LayerQuote
import nz.bushline.shared.tileapi.Point

/** The layer id of the vector Topo in area records and quotes. */
const val TOPO_LAYER = "topo"

/** Release layers areas no longer take: the raster Topo50, replaced by the vector Topo. */
val RETIRED_LAYERS = setOf("topo50")

/**
 * The vector Topo part of offline areas: the tiles of both packs (Topo50 and Topo250) touching an area's
 * bounding box, what they cost, and the plan [pins] downloads.
 */
class AreaTopo(val pins: TopoPins, private val index: TopoIndex) {
    private val cache = object : LinkedHashMap<String, LongArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LongArray>?) = size > 32
    }

    /** Every tile of [pack] on every level touching [ring]'s bounding box; empty if the header cannot be read. */
    fun tiles(pack: TopoPacks.Pack, ring: List<Point>): LongArray {
        val w = ring.minOf { it.lon }; val s = ring.minOf { it.lat }; val e = ring.maxOf { it.lon }; val n = ring.maxOf { it.lat }
        val key = "${pack.pointer.name} $w $s $e $n"
        synchronized(cache) { cache[key]?.let { return it } }
        val found = index.tilesIn(pack.head, w, s, e, n)?.takeIf { it.size % 5 == 0 } ?: LongArray(0)
        return found.also { synchronized(cache) { cache[key] = it } }
    }

    /**
     * Topo for [ring] as one layer of a quote, or null when no pack is known. Its bytes are exact; its download
     * leaves out blocks already kept for other areas.
     */
    fun quote(packs: List<TopoPacks.Pack>, ring: List<Point>): LayerQuote? {
        if (packs.isEmpty()) return null
        val each = packs.map { it to tiles(it, ring) }
        val count = each.sumOf { it.second.size / 5 }
        val bytes = each.sumOf { (_, t) -> (0 until t.size / 5).sumOf { t[it * 5 + 4] } }
        val download = each.sumOf { (p, t) -> pins.missingBytes(p.pointer.name, t) }
        return LayerQuote(TOPO_LAYER, "Topo", count, bytes, download, if (count > 0) 1.0 else 0.0, emptyList())
    }

    /** Records what area [id] downloads to have Topo from [packs]. */
    fun plan(id: String, packs: List<TopoPacks.Pack>, ring: List<Point>) = pins.plan(id, packs.map { TopoPins.Need(it, tiles(it, ring)) })

    /**
     * The download that brings [rec]'s Topo to [packs], or null when it has them or is already getting them.
     * Tiles of different packs cannot be matched, so it is the whole Topo of the area, less blocks already here.
     */
    fun offer(rec: AreaRecord, have: TopoPins.AreaPins?, packs: List<TopoPacks.Pack>): Long? {
        if (TOPO_LAYER !in rec.layers || packs.isEmpty() || have?.pending != null) return null
        if (have?.installed?.packs == packs.map { it.pointer.name }) return null
        return quote(packs, rec.ring)?.downloadBytes
    }

    /** Topo as one layer of an installed area's facts. */
    fun installed(have: TopoPins.AreaPins?): LayerQuote? = have?.installed?.let {
        LayerQuote(TOPO_LAYER, "Topo", it.tiles, it.bytes, 0, if (it.tiles > 0) 1.0 else 0.0, emptyList())
    }
}
