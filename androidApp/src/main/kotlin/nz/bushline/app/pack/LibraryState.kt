package nz.bushline.app.pack

import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.StorageUsage
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.pack.PackManifest

/** Which installed pack the map shows. */
sealed interface MapSource {
    data object Bundled : MapSource
    data class Downloaded(val packId: String) : MapSource

    fun encode(): String = when (this) { Bundled -> "bundled"; is Downloaded -> "downloaded:$packId" }

    companion object {
        fun decode(v: String?): MapSource = v?.removePrefix("downloaded:")?.takeIf { it != v }?.let(::Downloaded) ?: Bundled
    }
}

/** Hosted metadata whose bytes, hash and catalogue allowlisting were verified on fetch. */
data class AvailablePack(val manifest: HostedManifest, val projection: PackManifest, val readiness: Readiness, val coverage: PackCoverage) {
    val packId get() = manifest.packId
    val revision get() = manifest.revision
}

sealed interface CatalogueState {
    /** This build has no pack server; nothing can be downloaded. */
    data object NotConfigured : CatalogueState
    data object Idle : CatalogueState
    data object Loading : CatalogueState
    data class Failed(val message: String) : CatalogueState
    /** [unverified] counts listed packs whose metadata failed verification and are not offered. */
    data class Loaded(val packs: List<AvailablePack>, val unverified: Int) : CatalogueState
}

sealed interface StoreStatus {
    data object Opening : StoreStatus
    data object Ready : StoreStatus
    data class Unavailable(val message: String) : StoreStatus
}

data class DownloadedPack(val manifest: HostedManifest, val projection: PackManifest, val readiness: Readiness, val coverage: PackCoverage) {
    val packId get() = manifest.packId
    val revision get() = manifest.revision
    /** Bytes of this pack's components; shared objects are counted once in [StorageUsage.uniqueObjectBytes]. */
    val logicalBytes: Long get() = manifest.components.sumOf { it.objectRef.bytes }
}

/** A durable pending job. [durableBytes] counts only bytes fsynced and journalled, never an unsynced tail. */
data class JobUi(
    val packId: String,
    val revision: String,
    val label: String,
    val state: DownloadState,
    val durableBytes: Long,
    val totalBytes: Long,
    val message: String? = null,
    /** True only while this process is running the transfer; a RUNNING record without it is stale. */
    val live: Boolean = false,
)

data class LibraryState(
    val bundled: PackState = PackState.Loading,
    val store: StoreStatus = StoreStatus.Opening,
    val downloaded: List<DownloadedPack> = emptyList(),
    val jobs: List<JobUi> = emptyList(),
    val catalogue: CatalogueState = CatalogueState.Idle,
    val usage: StorageUsage? = null,
    val selection: MapSource = MapSource.Bundled,
    /** Set when the chosen pack could not be opened and the map fell back. */
    val selectionProblem: String? = null,
) {
    val busy: Boolean get() = jobs.any { it.live }
    fun job(packId: String) = jobs.firstOrNull { it.packId == packId }
    fun downloaded(packId: String) = downloaded.firstOrNull { it.packId == packId }
}

sealed interface MapPackState {
    data object Loading : MapPackState
    data class Unavailable(val bundled: PackState) : MapPackState
    data class Ready(val handle: MapPackHandle) : MapPackState
}
