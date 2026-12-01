package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.DownloadPlan
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Dedicated DownloadStore owner; never mix area receipts with legacy fixture pack receipts. */
class AreaStore(val store: DownloadStore, private val metadataClient: MetadataClient) : InstalledTiles, Closeable {
    // Tile requests read this snapshot: the store's monitor is held for whole transfers.
    @Volatile private var view = View(InstalledTiles { _, _, _ -> null }, emptyList())
    private val refreshLock = Any()
    // Lease release takes the store monitor, so a tile reader that retires a snapshot hands it off.
    private val retirement = Executors.newSingleThreadExecutor { Thread(it, "area-snapshot-retire").apply { isDaemon = true } }

    init { refresh() }

    fun install(id: String, revision: String, plan: DownloadPlan, metadata: VerifiedRelease, check: () -> Unit = {}, progress: (TransferProgress) -> Unit = {}): StoredPack {
        val verified = metadataClient.decode(metadata.snapshot)
        val allowed = verified.indices.flatMap { i -> listOfNotNull(i.layer.overview?.blob) + i.cells.map { it.archive.blob } }.toSet()
        require(plan.objects.all { it in allowed }) { "Area objects are not in the verified release" }
        return store.installBlocking(HostedManifest.area(id, revision, plan.objects, metadata.snapshot.decodeToString()), check, progress = progress)
            .also { refresh() }
    }
    override fun resolve(release: String, layer: String, tile: nz.bushline.shared.tileapi.Tile): InstalledTile? {
        val v = retainView()
        try { return v.tiles.resolve(release, layer, tile) } finally {
            // After close() nothing transfers, so a late reader can retire inline.
            if (v.release()) try { retirement.execute { retire(v) } } catch (_: RejectedExecutionException) { retire(v) }
        }
    }
    fun acquire(id: String): PackLease? = store.acquire(id)
    fun delete(id: String) = store.deletePack(id).also { refresh() }
    fun discard(id: String) = store.discardJob(id)
    fun installedHashes(): Set<String> = store.installedIds().flatMap { id ->
        store.installedManifest(id)!!.components.map { it.objectRef.sha256 }
    }.toSet()

    /** Rebuilds the resolver snapshot; the replaced one closes its leases after its last reader. */
    fun refresh() = synchronized(refreshLock) {
        val leases = mutableListOf<PackLease>()
        val layers = try {
            store.installedIds().flatMap { id ->
                val lease = store.acquire(id) ?: return@flatMap emptyList()
                leases += lease
                val metadata = metadataClient.decode(lease.pack.manifest.sourceManifestJson.toByteArray())
                metadata.indices.map { ArchiveTiles.InstalledLayer(it, metadata.release.published, lease.pack.files) }
            }
        } catch (e: Throwable) { leases.forEach { it.close() }; throw e }
        val old = view
        view = View(ArchiveTiles { layers }, leases)
        if (old.release()) retire(old)
    }

    /** Releases the snapshot's leases so the store can close. */
    override fun close() {
        synchronized(refreshLock) {
            val old = view
            view = View(InstalledTiles { _, _, _ -> null }, emptyList())
            if (old.release()) retire(old)
        }
        retirement.shutdown()
        retirement.awaitTermination(10, TimeUnit.SECONDS)
    }

    /** Closes a snapshot's leases, then reclaims objects that only it was keeping, e.g. after delete. */
    private fun retire(v: View) { v.closeLeases(); store.collectGarbage() }

    private fun retainView(): View { while (true) { val v = view; if (v.retain()) return v } }

    private class View(val tiles: InstalledTiles, private val leases: List<PackLease>) {
        private val refs = AtomicInteger(1)
        fun retain(): Boolean {
            while (true) { val n = refs.get(); if (n == 0) return false; if (refs.compareAndSet(n, n + 1)) return true }
        }
        /** True when this was the last reference; the caller must then retire the view. */
        fun release(): Boolean = refs.decrementAndGet() == 0
        fun closeLeases() = leases.forEach { it.close() }
    }
}
