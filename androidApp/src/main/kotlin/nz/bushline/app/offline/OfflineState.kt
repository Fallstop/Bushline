package nz.bushline.app.offline

import nz.bushline.app.download.StorageUsage
import nz.bushline.shared.offline.AreaQuote
import nz.bushline.shared.tileapi.Point

enum class JobPhase { Queued, Starting, WaitingForNetwork, Running, Paused, Cancelled, Failed }

/** [doneBytes] counts durable (fsynced and journalled) bytes this job has fetched, never an unsynced tail. */
data class AreaJobUi(val phase: JobPhase, val doneBytes: Long, val totalBytes: Long, val message: String?, val update: Boolean)

/** [ownBytes] is what deleting the area frees: archives that no other area or pending download keeps. */
data class InstalledUi(val release: String, val published: String, val bytes: Long, val ownBytes: Long, val quote: AreaQuote?)

/**
 * A newer release changes this area's archives, or a newer Topo pack is out. [downloadBytes] is the exact transfer
 * after dedupe, [topoBytes] included; [topoFirst] means the area has no vector Topo yet (made with the raster Topo50).
 */
data class UpdateUi(val release: String, val downloadBytes: Long, val changed: Int, val topoBytes: Long = 0, val topo: Boolean = false, val topoFirst: Boolean = false)

data class AreaUi(val record: AreaRecord, val installed: InstalledUi?, val job: AreaJobUi?, val update: UpdateUi?) {
    val id get() = record.id
    val name get() = record.name
}

data class OfflineUi(
    val opening: Boolean = true,
    /** The build has a map server origin. Without one nothing can be downloaded, but installed areas still work. */
    val configured: Boolean = false,
    val release: String? = null,
    val areas: List<AreaUi> = emptyList(),
    val usage: StorageUsage? = null,
    val installedHashes: Set<String> = emptySet(),
    val problem: String? = null,
    /** Archives and Topo blocks of installed areas only, each counted once; unfinished downloads are not areas yet. */
    val installedBytes: Long = 0,
    /** Topo blocks kept for areas on disk, unfinished downloads included. */
    val topoDiskBytes: Long = 0,
) {
    fun area(id: String) = areas.firstOrNull { it.id == id }
    val installed get() = areas.filter { it.installed != null }
    val busy get() = areas.any { it.job?.phase == JobPhase.Running }
}

/** The area being chosen. [layers] null means the default: every layer the area has. */
data class AreaDraft(val ring: List<Point>? = null, val layers: Set<String>? = null, val name: String? = null)

/** [totalBytes] and [downloadBytes] cover every selected layer, the vector Topo included; [quote]'s plan is the rest. */
data class QuoteUi(
    val quote: AreaQuote?, val selected: Set<String>, val suggestedName: String, val problem: String?, val freeBytes: Long?,
    val ring: List<Point>? = null, val totalBytes: Long = 0, val downloadBytes: Long = 0,
)
