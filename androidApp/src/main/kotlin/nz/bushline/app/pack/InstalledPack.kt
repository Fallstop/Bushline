package nz.bushline.app.pack

import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.pack.PackManifest
import java.io.File

/** Where a pack's verified files came from. Both are local by the time a map reads them. */
sealed interface PackOrigin {
    data object Bundled : PackOrigin
    data class Downloaded(val revision: String) : PackOrigin
}

/**
 * A pack whose every component passed size and SHA-256 checks, and that [RenderBinding] judged
 * renderable. [sourceJson] is the complete publisher manifest, kept for coverage and provenance
 * fields the typed [manifest] projection drops.
 */
data class InstalledPack(
    val manifest: PackManifest,
    val files: Map<String, File>,
    val tracks: List<DocTrack>,
    val huts: List<DocHut>,
    val origin: PackOrigin = PackOrigin.Bundled,
    val coverage: PackCoverage = PackCoverage.EMPTY,
    val sourceJson: String? = null,
) {
    fun file(componentId: String): File = files.getValue(componentId)
    val bytesOnDisk: Long get() = files.values.distinct().sumOf { it.length() }
}

sealed interface PackState {
    data object Loading : PackState
    /** The build carries no fixture (built with -Pbushline.allowMissingFixture=true). */
    data object NotBundled : PackState
    data class Failed(val reason: String) : PackState
    data class Ready(val pack: InstalledPack) : PackState
}
