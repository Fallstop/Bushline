package nz.bushline.app.offline

import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.StorageUsage
import nz.bushline.app.download.StoredJob
import nz.bushline.app.tileapi.AreaStore
import nz.bushline.app.topo.TopoPins
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.offline.AreaQuote
import nz.bushline.shared.tileapi.AreaPlanner

internal data class Receipt(val manifest: HostedManifest, val metadata: VerifiedRelease, val missing: Set<String> = emptySet()) {
    val hashes = manifest.components.map { it.objectRef.sha256 }.toSet() - missing
    val missingBytes = manifest.components.sumOf { if (it.objectRef.sha256 in missing) it.objectRef.bytes else 0L }
}

/** The store's view, read only while no transfer holds its monitor. */
internal data class StoreSnap(
    val installed: Map<String, Receipt> = emptyMap(),
    val jobs: Map<String, StoredJob> = emptyMap(),
    val jobReleases: Map<String, String> = emptyMap(),
    val durable: Map<String, Map<String, Long>> = emptyMap(),
    val usage: StorageUsage? = null,
    /** The vector Topo blocks areas keep, beside the store. */
    val topo: TopoPins.Status = TopoPins.Status(),
) {
    val hashes: Set<String> = installed.values.flatMap { it.hashes }.toSet()

    /** A Topo download not finished yet. */
    fun topoPending(id: String) = topo.areas[id]?.pending

    /** A prepared job can finish without a network or a JobScheduler host.
     * A partial file never counts, even if its last chunk has arrived. */
    fun readyHere(rec: AreaRecord): Boolean {
        if (rec.updateRequested) return false
        val job = jobs[rec.id]
        val pending = topoPending(rec.id)
        if (job == null && pending == null) return false
        if (TOPO_LAYER in rec.layers && pending == null && topo.areas[rec.id]?.installed == null) return false
        if (job == null && rec.id !in installed) return false
        return (pending == null || pending.missing == 0L) &&
            job?.manifest?.components.orEmpty().all { it.objectRef.sha256 in hashes }
    }

    companion object {
        /** Receipts are immutable per area revision, so their decoded metadata is cached across reads. */
        fun read(areas: AreaStore, decode: (String, HostedManifest) -> VerifiedRelease, pins: TopoPins? = null): StoreSnap {
            val s = areas.store
            val unavailable = s.missingObjects()
            val installed = s.installedIds().associateWith { id -> s.installedManifest(id)!!.let { m ->
                val missing = if (unavailable.isEmpty()) emptySet() else m.components.mapNotNullTo(HashSet()) { it.objectRef.sha256.takeIf(unavailable::contains) }
                Receipt(m, decode(id, m), missing)
            } }
            val jobs = s.jobs().associateBy { it.manifest.packId }
            return StoreSnap(installed, jobs, jobs.mapValues { decode(it.key, it.value.manifest).release.id },
                jobs.mapValues { s.durableBytes(it.value.manifest) }, s.usage(), pins?.status() ?: TopoPins.Status())
        }
    }
}

/**
 * Live transfer counters, written by the transfer thread and read when publishing. The store's objects count
 * from [base] (already on the phone) to [total]; the Topo blocks from [topoDone] to [topoTotal].
 */
internal class Running(
    val id: String, val host: TransferHost?, val control: nz.bushline.app.download.DownloadControl,
    durable: Map<String, Long>, val base: Long, val total: Long, @Volatile var name: String, val ring: List<nz.bushline.shared.tileapi.Point>,
    private val topoTotal: Long = 0, topoDone: Long = 0,
) {
    private val bytes = java.util.concurrent.ConcurrentHashMap(durable)
    private val topo = java.util.concurrent.atomic.AtomicLong(topoDone)
    private val blocks = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun progress(sha: String, durable: Long) { bytes[sha] = durable }
    fun topoProgress(kept: Long) { topo.addAndGet(kept) }
    fun topoKept(pack: String, tiles: LongArray, batch: List<Int>) = batch.forEach { i ->
        blocks[nz.bushline.shared.offline.AreaPieces.topoKey(pack, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2])] = tiles[i * 5 + 4]
    }
    /** Writes what this transfer has made durable, piece by piece, over [done]. */
    fun overlay(done: MutableMap<String, Long>) { done.putAll(bytes); done.putAll(blocks) }
    val done: Long get() = (bytes.values.sum() - base).coerceAtLeast(0) + topo.get().coerceAtMost(topoTotal)
    /** What this download fetches in all. */
    val size: Long get() = total - base + topoTotal
}

internal object AreaUiBuilder {
    /** [topo] is the download that brings an area's Topo to the newest packs, null when it has them. */
    fun offers(recs: Map<String, AreaRecord>, snap: StoreSnap, current: VerifiedRelease?, topo: (AreaRecord) -> Long? = { null }): Map<String, UpdateUi> {
        val raster = rasterOffers(recs, snap, current)
        return snap.installed.keys.mapNotNull { id ->
            val rec = recs[id] ?: return@mapNotNull null
            val t = topo(rec)
            val r = raster[id]
            if (t == null) return@mapNotNull r?.let { id to it }
            id to UpdateUi(r?.release ?: current?.release?.id ?: snap.installed.getValue(id).metadata.release.id,
                (r?.downloadBytes ?: 0) + t, r?.changed ?: 0, t, topo = true, topoFirst = snap.topo.areas[id]?.installed == null)
        }.toMap()
    }

    private fun rasterOffers(recs: Map<String, AreaRecord>, snap: StoreSnap, current: VerifiedRelease?): Map<String, UpdateUi> {
        val release = current ?: return emptyMap()
        return snap.installed.mapNotNull { (id, receipt) ->
            val rec = recs[id] ?: return@mapNotNull null
            if (receipt.metadata.release.id == release.release.id) {
                return@mapNotNull if (receipt.missing.isEmpty()) null
                else id to UpdateUi(release.release.id, receipt.missingBytes, receipt.missing.size)
            }
            val indices = release.indices.filter { it.layer.id in rec.layers && it.layer.id !in RETIRED_LAYERS }
            if (indices.isEmpty()) return@mapNotNull null
            val plan = runCatching { rec.plan(indices, snap.hashes, receipt.hashes, rec.tilesFor(indices, receipt.manifest.tiles)) }.getOrNull()
                ?: return@mapNotNull null
            // Same archives under a new release name render identically: nothing to offer.
            if (plan.objects.map { it.sha256 }.toSet() == receipt.hashes) return@mapNotNull null
            id to UpdateUi(release.release.id, plan.downloadBytes, (plan.objects.map { it.sha256 }.toSet() - receipt.hashes).size)
        }.toMap()
    }

    /** Records for store areas that have none, framed by the cells they hold. */
    fun orphans(snap: StoreSnap, known: Set<String>): List<AreaRecord> =
        (snap.installed.keys + snap.jobs.keys - known).mapNotNull { id ->
            val m = snap.installed[id]?.manifest ?: snap.jobs.getValue(id).manifest
            val meta = snap.installed[id]?.metadata ?: return@mapNotNull null
            val hashes = m.components.map { it.objectRef.sha256 }.toSet()
            val cells = meta.indices.flatMap { i -> i.cells.filter { it.archive.blob.sha256 in hashes }.map { i.layer to it } }
            // A small area may consist exclusively of individual tiles. Use
            // its finest level to avoid framing the whole country at z0.
            val parts = m.tiles.flatMap { it.parts.keys }
            val finest = parts.maxOfOrNull { it.z }
            val ground = cells.map { (l, c) -> nz.bushline.shared.tileapi.Tile(l.cellZoom, c.x, c.y) } +
                parts.filter { it.z == finest }
            if (ground.isEmpty()) return@mapNotNull null
            val bounds = ground.map(::tileBounds)
            val ring = AreaPlanner.bounds(nz.bushline.shared.tileapi.Bounds(bounds.minOf { it[0] }, bounds.minOf { it[1] }, bounds.maxOf { it[2] }, bounds.maxOf { it[3] }))
            // Its old revision counter is unknown; starting high keeps new revisions clear of used ones.
            val layers = cells.mapTo(mutableSetOf()) { AreaRecords.migrateLayer(it.first.id) }
            m.tiles.mapTo(layers) { it.layer.id }
            AreaRecord(id, "Offline area", ring, layers, 0, wanted = false, next = 1000)
        }

    private fun tileBounds(t: nz.bushline.shared.tileapi.Tile): DoubleArray {
        val n = (1L shl t.z).toDouble()
        fun lat(y: Double) = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2 * y / n))))
        return doubleArrayOf(t.x / n * 360 - 180, lat(t.y + 1.0), (t.x + 1) / n * 360 - 180, lat(t.y.toDouble()))
    }

    fun build(
        recs: Map<String, AreaRecord>, snap: StoreSnap, running: Running?, failures: Map<String, String>, notes: Map<String, String>,
        offers: Map<String, UpdateUi>, waiting: JobPhase, configured: Boolean, release: String?,
        quoteOf: (AreaRecord, Receipt) -> AreaQuote?,
    ): OfflineUi {
        val areas = recs.values.sortedBy { it.created }.map { rec ->
            val receipt = snap.installed[rec.id]
            // Deleting frees only what nothing else keeps: other areas and pending downloads both pin archives.
            val others = snap.installed.filterKeys { it != rec.id }.values.flatMap { it.hashes }.toSet() +
                snap.jobs.filterKeys { it != rec.id }.values.flatMap { j -> j.manifest.components.map { it.objectRef.sha256 } }
            val topo = snap.topo.areas[rec.id]
            val installed = receipt?.let { r ->
                val unique = r.manifest.components.filterNot { it.objectRef.sha256 in r.missing }.distinctBy { it.objectRef.sha256 }
                InstalledUi(r.metadata.release.id, r.metadata.release.published, unique.sumOf { it.objectRef.bytes } + (topo?.installed?.let { it.bytes - it.missing } ?: 0),
                    unique.filter { it.objectRef.sha256 !in others }.sumOf { it.objectRef.bytes } + (topo?.ownBytes ?: 0), quoteOf(rec, r),
                    r.missingBytes + (topo?.installed?.missing ?: 0),
                    TOPO_LAYER in rec.layers && (topo?.installed == null || topo.installed.missingIndex))
            }
            AreaUi(rec, installed, job(rec, snap, running, failures[rec.id], notes[rec.id], waiting),
                offers[rec.id].takeIf { snap.jobs[rec.id] == null && snap.topoPending(rec.id) == null && !rec.updateRequested })
        }
        val installedBytes = snap.installed.values.flatMap { r -> r.manifest.components.map { it.objectRef } }
            .distinctBy { it.sha256 }.sumOf { if (it.sha256 in snap.hashes) it.bytes else 0L }
        return OfflineUi(false, configured, release, areas, snap.usage, snap.hashes, installedBytes = installedBytes + snap.topo.keptBytes,
            topoDiskBytes = snap.topo.diskBytes)
    }

    private fun job(rec: AreaRecord, snap: StoreSnap, running: Running?, failure: String?, note: String?, waiting: JobPhase): AreaJobUi? {
        val stored = snap.jobs[rec.id]
        val update = snap.installed[rec.id] != null
        val topo = snap.topoPending(rec.id)
        if (running?.id == rec.id) return AreaJobUi(JobPhase.Running, running.done, running.size, null, update)
        if (stored == null && topo == null) {
            if (rec.wanted) return AreaJobUi(if (running != null) JobPhase.Queued else waiting, 0, 0, note, update)
            if (failure != null) return AreaJobUi(JobPhase.Failed, 0, 0, failure, update)
            // Queued, then paused before its turn: still an area to resume, not a dead record.
            return if (update) null else AreaJobUi(JobPhase.Paused, 0, 0, null, false)
        }
        val unique = stored?.manifest?.components.orEmpty().map { it.objectRef }.distinctBy { it.sha256 }
        val base = unique.filter { it.sha256 in snap.hashes }.sumOf { it.bytes }
        val done = ((snap.durable[rec.id]?.values?.sum() ?: 0) - base).coerceAtLeast(0) + (topo?.done ?: 0)
        val total = unique.sumOf { it.bytes } - base + (topo?.fetch ?: 0)
        // The store records an interrupted transfer as FAILED too; only a reason kept this run means Retry.
        val phase = when {
            rec.wanted -> if (running != null) JobPhase.Queued else waiting
            failure != null -> JobPhase.Failed
            stored?.state == DownloadState.CANCELLED -> JobPhase.Cancelled
            else -> JobPhase.Paused
        }
        return AreaJobUi(phase, done, total, if (rec.wanted) note else failure, update)
    }

}
