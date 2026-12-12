package nz.bushline.app.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.topo.TopoPins
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.offline.AreaPieces
import nz.bushline.shared.offline.Piece
import nz.bushline.shared.offline.TopoGrid
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Point

/** Release layers in the order a download fetches them: small and coarse first, aerial photos (the bulk) last. */
val ARCHIVE_ORDER = listOf("osm", "elevation", "satellite", "aerial")

/**
 * The ground pieces of each unfinished download and how much of each is durable, for drawing it on the map.
 * Everything comes from what the store and the Topo pins already record: the job's manifest and verified
 * metadata, the planned Topo blocks, journalled partial bytes and blocks on disk. Nothing is estimated.
 */
internal class AreaFills(private val pins: TopoPins, private val partial: (String) -> java.io.File?) {
    private val cache = HashMap<String, Pair<String, List<Piece>>>()
    /** Per cell archive part-way in: its squares on the ring and, once its directory is durable, their tile ends. */
    private val squares = java.util.concurrent.ConcurrentHashMap<String, Pair<Map<Long, List<Point>>, ArchiveSquares?>>()
    private val _fills = MutableStateFlow<Map<String, AreaFill>>(emptyMap())
    val fills: StateFlow<Map<String, AreaFill>> = _fills.asStateFlow()

    /** The transfer and the visible fill share a single order, including individual tiles. */
    fun order(indices: List<CellIndex>, job: HostedManifest): Comparator<String> {
        val archives = job.components.filter { it.format == "pmtiles" }.mapTo(HashSet()) { it.objectRef.sha256 }
        return AreaPieces.fetchOrder(indices, ARCHIVE_ORDER, job.tiles, archives)
    }

    /**
     * Recomputed on the worker after each publish; [durable] is the store's view, stale for the running area.
     * Archives already [installed] and Topo blocks already kept for other areas are left out, as the download's
     * own bytes leave them out.
     */
    fun refresh(recs: Map<String, AreaRecord>, jobs: Map<String, HostedManifest>, durable: Map<String, Map<String, Long>>,
                decode: (String, HostedManifest) -> VerifiedRelease, running: Running?, installed: Set<String>, installedAreas: Set<String>) {
        val out = HashMap<String, AreaFill>()
        for (rec in recs.values) {
            val job = jobs[rec.id]
            // A new area's Topo comes first; once it is in, it stays part of the download until the area is.
            val topo = pins.planned(rec.id, finished = job != null && rec.id !in installedAreas)
            if (job == null && topo == null) continue
            val sig = "${job?.revision}|${topo?.joinToString(",") { "${it.pack}:${it.tiles.size}" }}"
            val held = topo.orEmpty().flatMap { p ->
                p.held.indices.filter { p.held[it] }.map { i -> AreaPieces.topoKey(p.pack, p.tiles[i * 5], p.tiles[i * 5 + 1], p.tiles[i * 5 + 2]) }
            }.toHashSet()
            val pieces = (cache[rec.id]?.takeIf { it.first == sig }?.second
                ?: runCatching { pieces(rec, job, topo, decode) }.getOrDefault(emptyList()).also { cache[rec.id] = sig to it })
                .filter { it.key !in installed && it.key !in held }
            val done = HashMap<String, Long>()
            if (job != null) durable[rec.id]?.let(done::putAll)
            topo?.forEach { p ->
                for (i in p.kept.indices) if (p.kept[i]) done[AreaPieces.topoKey(p.pack, p.tiles[i * 5], p.tiles[i * 5 + 1], p.tiles[i * 5 + 2])] = p.tiles[i * 5 + 4]
            }
            if (running?.id == rec.id) running.overlay(done)
            out[rec.id] = fill(rec, pieces, done)
        }
        cache.keys.retainAll(out.keys)
        squares.keys.retainAll(out.values.flatMap { f -> f.pieces.map { it.key } }.toSet())
        _fills.value = out
    }

    /** The running transfer's newest durable bytes, from its thread. */
    fun live(r: Running) = nz.bushline.app.Perf.span("areas.fill") {
        _fills.update { m ->
            val f = m[r.id] ?: return@update m
            m + (r.id to fill(r.ring, f.pieces, HashMap(f.done).also(r::overlay)))
        }
    }

    private fun fill(rec: AreaRecord, pieces: List<Piece>, done: Map<String, Long>) = fill(rec.ring, pieces, done)

    /** The fill, with the arrived squares of any cell archive that is part-way in. */
    private fun fill(ring: List<Point>, pieces: List<Piece>, done: Map<String, Long>): AreaFill {
        val arrived = HashMap<String, List<List<Point>>>()
        val grids = HashMap<String, List<List<Point>>>()
        for (p in pieces) {
            val d = done[p.key] ?: continue
            val cell = p.cell ?: continue
            if (d <= 0 || d >= p.bytes) continue
            val zoom = AreaPieces.squareZoom(ring, cell)
            if (zoom == cell.zoom) continue
            val (shapes, ends) = squares[p.key]?.takeIf { it.second != null }
                ?: (AreaPieces.squares(cell, zoom, ring) to partial(p.key)?.let { nz.bushline.app.Perf.span("areas.squares.read") { ArchiveSquares.read(it, zoom, d) } }).also { squares[p.key] = it }
            // Until its directory is in, nothing of the cell can be placed: it shows as arriving, with no ground yet.
            arrived[p.key] = ends?.arrived(d).orEmpty().mapNotNull { shapes[it] }
            grids[p.key] = shapes.values.toList()
        }
        return AreaFill(pieces, done, arrived, grids)
    }

    private fun pieces(rec: AreaRecord, job: HostedManifest?, topo: List<TopoPins.Planned>?, decode: (String, HostedManifest) -> VerifiedRelease): List<Piece> {
        val blocks = topo.orEmpty().flatMap { p ->
            val grid = p.head?.let(TopoGrid::read) ?: return@flatMap emptyList()
            // Blocks are fetched in file order, which is level, row, column.
            val order = (0 until p.tiles.size / 5).sortedBy { p.tiles[it * 5 + 3] }
            AreaPieces.topo(p.pack, grid, LongArray(order.size * 5) { k -> p.tiles[order[k / 5] * 5 + k % 5] }, rec.ring)
        }
        if (job == null) return blocks
        val indices = decode(rec.id, job).indices
        val objects = job.components.filter { it.format == "pmtiles" }.map { Blob(it.objectRef.sha256, it.objectRef.bytes) }
        val archives = AreaPieces.archives(indices, rec.ring, objects)
            .map { if (it.layer in RETIRED_LAYERS) it.copy(layer = TOPO_LAYER) else it }
        val tiles = job.tiles.flatMap { AreaPieces.tiles(it, rec.ring) }
        return blocks + (archives + tiles).distinctBy { it.key }.sortedWith(compareBy(order(indices, job)) { it.key })
    }
}
