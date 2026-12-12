package nz.bushline.shared.offline

import kotlinx.serialization.json.*
import nz.bushline.shared.tileapi.*
import kotlin.math.*

/** One survey or map series that draws pixels inside the area. */
data class SourceInfo(
    val id: String, val title: String, val resolutionMetres: Double?,
    val captureStart: String?, val captureEnd: String?,
)

/**
 * What one layer adds to an area. [bytes] is the exact size of its archives; [downloadBytes] leaves
 * out archives already on the device. [coverage] is the share of the ring that lies inside cells
 * holding data: a cell may still be only partly surveyed, so for imagery it is an upper bound.
 */
data class LayerQuote(
    val id: String, val name: String, val cells: Int, val bytes: Long, val downloadBytes: Long,
    val coverage: Double, val sources: List<SourceInfo>,
)

/** [plan] covers the selected layers together, deduplicated across them and against the device. */
data class AreaQuote(val layers: List<LayerQuote>, val selected: Set<String>, val plan: DownloadPlan?, val size: RingSize) {
    fun layer(id: String) = layers.firstOrNull { it.id == id }
}

object AreaQuotes {
    /** Every zoom a layer publishes: archives hold whole cells, so a lower cap would not save bytes. */
    val ALL_ZOOMS = 0..26

    fun quote(indices: List<CellIndex>, ring: List<Point>, selected: Set<String>,
              installed: Set<String> = emptySet(), previous: Set<String> = emptySet()): AreaQuote {
        return prepare(indices, ring, installed).select(selected, previous)
    }

    class Options internal constructor(
        val layers: List<LayerQuote>, private val plans: Map<String, DownloadPlan>,
        private val size: RingSize, private val installed: Set<String>,
    ) {
        /** Substitute exact tile bytes without changing coverage or survey provenance. */
        fun withTiles(receipts: List<TileReceipt>): Options {
            if (receipts.isEmpty()) return this
            val changed = receipts.associate { set ->
                val id = set.layer.id
                val kept = plans.getValue(id).objects.filterNot { it.sha256 in set.archives }
                id to AreaPlanner.combine(kept + set.blobs, installed, emptySet())
            }
            val revised = layers.map { layer ->
                val plan = changed[layer.id] ?: return@map layer
                layer.copy(bytes = plan.totalBytes, downloadBytes = plan.downloadBytes)
            }
            return Options(revised, plans + changed, size, installed)
        }

        /** A switch changes only which objects are in the total, never their geometry. */
        fun select(selected: Set<String>, previous: Set<String> = emptySet()): AreaQuote {
            val chosen = plans.filterKeys { it in selected }
            val plan = if (chosen.isEmpty()) null
                else AreaPlanner.combine(chosen.values.flatMap { it.objects }, installed, previous)
            return AreaQuote(layers, selected, plan, size)
        }
    }

    fun prepare(indices: List<CellIndex>, ring: List<Point>, installed: Set<String> = emptySet()): Options {
        val shape = Selection(ring)
        val m = shape.projected(::Merc)
        val ringArea = area(m)
        val plans = mutableMapOf<String, DownloadPlan>()
        val layers = indices.map { index ->
            val zoom = index.layer.cellZoom
            val n = (1L shl zoom).toDouble()
            val used = mutableSetOf<String>()
            var overlap = 0.0
            var count = 0
            val plan = AreaPlanner.collect(listOf(index), ALL_ZOOMS, installed, emptySet()) { _, cell ->
                if (!shape.intersects(zoom, cell.x, cell.y)) false else {
                    // Boundary-only contact includes the archive but contributes no survey area.
                    val part = clip(m, cell.x / n, cell.y / n, (cell.x + 1) / n, (cell.y + 1) / n)
                    val a = if (part.size >= 3) area(part) else 0.0
                    if (a > 0) {
                        count++
                        overlap += a
                        used.addAll(cell.sourceIds)
                    }
                    true
                }
            }
            plans[index.layer.id] = plan
            LayerQuote(
                index.layer.id, index.layer.name, count, plan.totalBytes, plan.downloadBytes,
                if (ringArea > 0) (overlap / ringArea).coerceIn(0.0, 1.0) else 0.0,
                sources(index.layer).filter { it.id in used },
            )
        }
        return Options(layers, plans, AreaGeometry.size(ring), installed)
    }

    fun sources(layer: Layer): List<SourceInfo> {
        val list = (layer.original["bushline"] as? JsonObject)?.get("sources") as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            SourceInfo(s("id") ?: return@mapNotNull null, s("title").orEmpty(),
                (o["resolutionMetres"] as? JsonPrimitive)?.doubleOrNull, s("captureStart"), s("captureEnd"))
        }
    }

    /** "0.25 m" or "0.075 to 0.3 m": the true ground resolution of the surveys, never the zoom. */
    fun resolution(sources: List<SourceInfo>): String? {
        val r = sources.mapNotNull { it.resolutionMetres }.distinct().sorted()
        if (r.isEmpty()) return null
        fun f(v: Double) = if (v >= 1) v.roundToInt().toString() else v.toString().trimEnd('0').trimEnd('.')
        return if (r.size == 1) "${f(r[0])} m" else "${f(r.first())} to ${f(r.last())} m"
    }

    /** "2024 to 2025" from capture dates, so an old survey reads as old. */
    fun years(sources: List<SourceInfo>): String? {
        val y = sources.flatMap { listOfNotNull(it.captureStart, it.captureEnd) }.map { it.take(4) }.distinct().sorted()
        return when { y.isEmpty() -> null; y.size == 1 -> y[0]; else -> "${y.first()} to ${y.last()}" }
    }
}
