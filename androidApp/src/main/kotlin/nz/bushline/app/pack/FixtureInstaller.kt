package nz.bushline.app.pack

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.pack.ManifestValidator
import nz.bushline.shared.pack.PackComponent
import nz.bushline.shared.pack.PackManifest
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Copies the bundled Anchorage fixture from APK assets into private storage, verifying size and
 * SHA-256 on the way. MapLibre reads PMTiles by absolute file path, so assets cannot be used in place.
 * Hosted packs use the separate download store; this directory only ever holds the bundled copy.
 */
class FixtureInstaller(private val context: Context) {

    suspend fun install(): PackState = withContext(Dispatchers.IO) {
        val manifestText = try {
            context.assets.open("$ASSET_ROOT/manifest.json").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            return@withContext PackState.NotBundled
        }
        runCatching { installFrom(PackManifest.parse(manifestText), manifestText) }
            .getOrElse { PackState.Failed(it.message ?: it::class.simpleName.orEmpty()) }
    }

    private fun installFrom(manifest: PackManifest, sourceJson: String): PackState {
        val problems = ManifestValidator.validate(manifest, REQUIRED)
        if (problems.isNotEmpty()) return PackState.Failed("Manifest problems: $problems")
        val readiness = RenderBinding.evaluate(manifest, ::assetExists)
        if (!readiness.renderable) return PackState.Failed("Not displayable: ${readiness.problems.joinToString("; ")}")
        val dir = File(context.filesDir, "packs/${manifest.packId}").apply { mkdirs() }
        val files = manifest.components.associate { c -> c.id to ensureInstalled(c, dir) }
        return PackState.Ready(
            InstalledPack(
                manifest = manifest,
                files = files,
                tracks = DocFeatures.parseTracks(files.getValue("doc-tracks").readText()),
                huts = DocFeatures.parseHuts(files.getValue("doc-huts").readText()),
                origin = PackOrigin.Bundled,
                coverage = PackCoverage.parse(sourceJson),
                sourceJson = sourceJson,
            ),
        )
    }

    private fun assetExists(path: String) = runCatching { context.assets.open(path).close() }.isSuccess

    private fun ensureInstalled(c: PackComponent, dir: File): File {
        val target = File(dir, c.fileName)
        // The marker records a completed verified copy; size alone would accept a torn write.
        val marker = File(dir, "${c.fileName}.verified")
        if (target.length() == c.bytes && marker.isFile && marker.readText() == c.sha256) return target
        context.assets.open("$ASSET_ROOT/objects/${File(c.localPath).name}").use { copyVerified(it, c, target) }
        marker.writeText(c.sha256)
        return target
    }

    companion object {
        const val ASSET_ROOT = "packs/anchorage"
        val REQUIRED = setOf("vector", "topo", "doc-tracks", "doc-huts", "attribution")

        /** Streams to a temporary file and only renames it into place once size and hash match. */
        fun copyVerified(input: InputStream, c: PackComponent, target: File) {
            val tmp = File(target.parentFile, "${target.name}.part")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                    total += n
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (total != c.bytes || sha != c.sha256) {
                tmp.delete()
                error("${c.id}: got $total bytes / $sha, expected ${c.bytes} / ${c.sha256}")
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                error("${c.id}: could not move verified copy into place")
            }
        }
    }
}
