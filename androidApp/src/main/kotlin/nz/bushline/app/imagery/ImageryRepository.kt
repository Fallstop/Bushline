package nz.bushline.app.imagery

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nz.bushline.app.pack.FixtureInstaller
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/** An installed, verified imagery archive. The file is immutable and never deleted while the process runs. */
data class ImageryPack(val manifest: ImageryManifest, val file: File)

sealed interface ImageryState {
    data object Preparing : ImageryState
    /** The APK was built without the local imagery object (see tooling/native-imagery/run.sh --restore). */
    data object NotIncluded : ImageryState
    data class Failed(val reason: String) : ImageryState
    /** Verified and stored, but this device's decoder failed the probe; the map never shows it. */
    data class Unsupported(val pack: ImageryPack, val reason: String) : ImageryState
    data class Ready(val pack: ImageryPack, val probeMillis: Double) : ImageryState
}

/**
 * Installs the bundled imagery once per process: asset → verified copy in [dir] → index → probe.
 * Older revisions are removed before the state becomes Ready, so nothing can still be drawing them.
 */
class ImageryRepository(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val dir: File,
    private val openAsset: (String) -> InputStream,
    private val decode: (ByteArray) -> DecodedAlpha? = AvifSupport::platformDecode,
    private val tested: Set<String> = ImageryBinding.TESTED,
) {
    private val _state = MutableStateFlow<ImageryState>(ImageryState.Preparing)
    val state: StateFlow<ImageryState> = _state.asStateFlow()

    fun start() {
        scope.launch(io) { _state.value = install() }
    }

    internal fun install(): ImageryState {
        val text = try {
            openAsset("$ASSET_ROOT/manifest.json").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            return ImageryState.NotIncluded
        }
        return runCatching {
            val m = ImageryManifest.parse(text)
            ImageryBinding.problem(m, tested)?.let { return ImageryState.Failed(it) }
            dir.mkdirs()
            val c = m.component
            val target = File(dir, c.fileName)
            val marker = File(dir, "${c.fileName}.verified")
            if (!(target.length() == c.bytes && marker.isFile && marker.readText() == c.sha256)) {
                openAsset("$ASSET_ROOT/${c.fileName}").use { FixtureInstaller.copyVerified(it, c, target) }
                marker.writeText(c.sha256)
            }
            dir.listFiles()?.filter { it.name != target.name && it.name != marker.name }?.forEach { it.delete() }
            val index = PmTilesIndex.open(target)
            ImageryBinding.archiveProblem(index.header, m)?.let { return ImageryState.Failed(it) }
            val pack = ImageryPack(m, target)
            when (val v = AvifSupport.check(index.tile(m.probe.z, m.probe.x, m.probe.y), m.probe, decode)) {
                is DecodeVerdict.Supported -> ImageryState.Ready(pack, v.millis)
                is DecodeVerdict.Unsupported -> ImageryState.Unsupported(pack, v.reason)
            }
        }.getOrElse { ImageryState.Failed(it.message ?: it::class.simpleName.orEmpty()) }
    }

    companion object {
        const val ASSET_ROOT = "imagery"
    }
}

/** The verified pack, whether or not this device can draw it (credits still apply to stored data). */
fun imageryPack(s: ImageryState): ImageryPack? = when (s) {
    is ImageryState.Ready -> s.pack
    is ImageryState.Unsupported -> s.pack
    else -> null
}
