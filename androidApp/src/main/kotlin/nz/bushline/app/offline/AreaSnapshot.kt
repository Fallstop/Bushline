package nz.bushline.app.offline

import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.StorageUsage
import nz.bushline.app.download.StoredJob
import nz.bushline.app.tileapi.AreaStore
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.offline.AreaQuote
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.tileapi.AreaPlanner

/** An area receipt with the verified release it was installed from. */
internal data class Receipt(val manifest: HostedManifest, val metadata: VerifiedRelease) {
    val hashes get() = manifest.components.map { it.objectRef.sha256 }.toSet()
}

/** The store's view, read only while no transfer holds its monitor. */
internal data class StoreSnap(
    val installed: Map<String, Receipt> = emptyMap(),
    val jobs: Map<String, StoredJob> = emptyMap(),
    val jobReleases: Map<String, String> = emptyMap(),
    val durable: Map<String, Map<String, Long>> = emptyMap(),
    val usage: StorageUsage? = null,
) {
    val hashes: Set<String> = installed.values.flatMap { it.hashes }.toSet()

    companion object {
        /** Receipts are immutable per area revision, so their decoded metadata is cached across reads. */
        fun read(areas: AreaStore, decode: (String, HostedManifest) -> VerifiedRelease): StoreSnap {
            val s = areas.store
            val installed = s.installedIds().associateWith { id -> s.installedManifest(id)!!.let { Receipt(it, decode(id, it)) } }
            val jobs = s.jobs().associateBy { it.manifest.packId }
            return StoreSnap(installed, jobs, jobs.mapValues { decode(it.key, it.value.manifest).release.id },
                jobs.mapValues { s.durableBytes(it.value.manifest) }, s.usage())
        }
    }
}

/** Live transfer counters, written by the transfer thread and read when publishing. */
internal class Running(
    val id: String, val host: TransferHost, val control: nz.bushline.app.download.DownloadControl,
    durable: Map<String, Long>, val base: Long, val total: Long, @Volatile var name: String,
) {
    private val bytes = java.util.concurrent.ConcurrentHashMap(durable)
    fun progress(sha: String, durable: Long) { bytes[sha] = durable }
    val done: Long get() = (bytes.values.sum() - base).coerceAtLeast(0)
}

internal object AreaUiBuilder {
    fun offers(recs: Map<String, AreaRecord>, snap: StoreSnap, current: VerifiedRelease?): Map<String, UpdateUi> {
        val release = current ?: return emptyMap()
        return snap.installed.mapNotNull { (id, receipt) ->
            val rec = recs[id] ?: return@mapNotNull null
            if (receipt.metadata.release.id == release.release.id) return@mapNotNull null
            val indices = release.indices.filter { it.layer.id in rec.layers }
            if (indices.isEmpty()) return@mapNotNull null
            val plan = runCatching { AreaPlanner.plan(indices, rec.ring, AreaQuotes.ALL_ZOOMS, snap.hashes, receipt.hashes) }.getOrNull()
                ?: return@mapNotNull null
            // Same archives under a new release name render identically: nothing to offer.
            if (plan.objects.map { it.sha256 }.toSet() == receipt.hashes) return@mapNotNull null
            id to UpdateUi(release.release.id, plan.downloadBytes, (plan.objects.map { it.sha256 }.toSet() - receipt.hashes).size)
        }.toMap()
    }

    fun build(
        recs: Map<String, AreaRecord>, snap: StoreSnap, running: Running?, failures: Map<String, String>, notes: Map<String, String>,
        offers: Map<String, UpdateUi>, networkUp: Boolean, configured: Boolean, release: String?,
        quoteOf: (AreaRecord, Receipt) -> AreaQuote?,
    ): OfflineUi {
        val areas = recs.values.sortedBy { it.created }.map { rec ->
            val receipt = snap.installed[rec.id]
            // Deleting frees only what nothing else keeps: other areas and pending downloads both pin archives.
            val others = snap.installed.filterKeys { it != rec.id }.values.flatMap { it.hashes }.toSet() +
                snap.jobs.filterKeys { it != rec.id }.values.flatMap { j -> j.manifest.components.map { it.objectRef.sha256 } }
            val installed = receipt?.let { r ->
                val unique = r.manifest.components.distinctBy { it.objectRef.sha256 }
                InstalledUi(r.metadata.release.id, r.metadata.release.published, unique.sumOf { it.objectRef.bytes },
                    unique.filter { it.objectRef.sha256 !in others }.sumOf { it.objectRef.bytes }, quoteOf(rec, r))
            }
            AreaUi(rec, installed, job(rec, snap, running, failures[rec.id], notes[rec.id], networkUp), offers[rec.id].takeIf { snap.jobs[rec.id] == null })
        }
        val installedBytes = snap.installed.values.flatMap { it.manifest.components.map { c -> c.objectRef } }.distinctBy { it.sha256 }.sumOf { it.bytes }
        return OfflineUi(false, configured, release, areas, snap.usage, snap.hashes, installedBytes = installedBytes)
    }

    private fun job(rec: AreaRecord, snap: StoreSnap, running: Running?, failure: String?, note: String?, networkUp: Boolean): AreaJobUi? {
        val stored = snap.jobs[rec.id]
        val update = snap.installed[rec.id] != null
        if (running?.id == rec.id) return AreaJobUi(JobPhase.Running, running.done, running.total - running.base, null, update)
        if (stored == null) {
            if (rec.wanted) return AreaJobUi(if (running != null) JobPhase.Queued else waiting(networkUp), 0, 0, note, update)
            if (failure != null) return AreaJobUi(JobPhase.Failed, 0, 0, failure, update)
            // Queued, then paused before its turn: still an area to resume, not a dead record.
            return if (update) null else AreaJobUi(JobPhase.Paused, 0, 0, null, false)
        }
        val unique = stored.manifest.components.map { it.objectRef }.distinctBy { it.sha256 }
        val base = unique.filter { it.sha256 in snap.hashes }.sumOf { it.bytes }
        val done = ((snap.durable[rec.id]?.values?.sum() ?: 0) - base).coerceAtLeast(0)
        val total = unique.sumOf { it.bytes } - base
        // The store records an interrupted transfer as FAILED too; only a reason kept this run means Retry.
        val phase = when {
            rec.wanted -> if (running != null) JobPhase.Queued else waiting(networkUp)
            failure != null -> JobPhase.Failed
            stored.state == DownloadState.CANCELLED -> JobPhase.Cancelled
            else -> JobPhase.Paused
        }
        return AreaJobUi(phase, done, total, if (rec.wanted) note else failure, update)
    }

    private fun waiting(networkUp: Boolean) = if (networkUp) JobPhase.Starting else JobPhase.WaitingForNetwork
}
