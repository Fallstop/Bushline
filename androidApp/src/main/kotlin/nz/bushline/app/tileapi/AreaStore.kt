package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.DownloadPlan

/** Dedicated DownloadStore owner; never mix area receipts with legacy fixture pack receipts. */
class AreaStore(val store: DownloadStore, private val metadataClient: MetadataClient) : InstalledTiles {
    fun install(id: String, revision: String, plan: DownloadPlan, metadata: VerifiedRelease, check: () -> Unit = {}, progress: (TransferProgress) -> Unit = {}): StoredPack {
        val verified = metadataClient.decode(metadata.snapshot)
        val allowed = verified.indices.flatMap { i -> listOfNotNull(i.layer.overview?.blob) + i.cells.map { it.archive.blob } }.toSet()
        require(plan.objects.all { it in allowed }) { "Area objects are not in the verified release" }
        return store.installBlocking(HostedManifest.area(id, revision, plan.objects, metadata.snapshot.decodeToString()), check, progress)
    }
    override fun resolve(release: String, layer: String, tile: nz.bushline.shared.tileapi.Tile): InstalledTile? {
        val leases = mutableListOf<PackLease>()
        try {
            val candidates = store.installedIds().flatMap { id ->
                val lease = store.acquire(id) ?: return@flatMap emptyList()
                leases += lease
                val metadata = metadataClient.decode(lease.pack.manifest.sourceManifestJson.toByteArray())
                metadata.indices.map { ArchiveTiles.InstalledLayer(it, metadata.release.published, lease.pack.files) }
            }
            return ArchiveTiles { candidates }.resolve(release, layer, tile)
        } finally { leases.forEach { it.close() } }
    }
    fun acquire(id: String): PackLease? = store.acquire(id)
    fun delete(id: String) = store.deletePack(id)
    fun discard(id: String) = store.discardJob(id)
    fun installedHashes(): Set<String> = store.installedIds().flatMap { id ->
        store.installedManifest(id)!!.components.map { it.objectRef.sha256 }
    }.toSet()
}
