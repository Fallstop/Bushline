// Frozen copy of androidApp/.../tileapi/MetadataClient.kt at a587781, the last client before datasets,
// running on the frozen parser beside it. Never update it.
package nz.bushline.app.legacy

import kotlinx.serialization.json.*
import nz.bushline.app.download.*
import java.io.File

data class VerifiedRelease(val release: Release, val indices: List<CellIndex>, val snapshot: ByteArray)

/** Synchronous IO API. A single fsynced snapshot publishes the entire verified metadata graph. */
class MetadataClient(private val transport: DownloadTransport, private val directory: File, private val disk: DurableFiles = DurableFiles()) {
    init { check(directory.isDirectory || directory.mkdirs()) }
    private val snapshot = File(directory, "verified.json")

    @Synchronized fun refresh(): VerifiedRelease {
        val pointer = fetch("/v1/release", JSON_LIMIT)
        val release = Release.parse(pointer)
        val layers = release.layers.map { ref ->
            val bytes = fetch(ref.json.url, JSON_LIMIT).also { verify(it, ref.json.blob) }
            val layer = Layer.parse(bytes, release.id, ref.id)
            val cells = fetch(layer.index.url, INDEX_LIMIT).also { verify(it, layer.index.blob) }
            CellIndex.parse(cells, layer)
            bytes to cells
        }
        val envelope = buildJsonObject {
            put("pointer", pointer.decodeToString())
            putJsonArray("layers") { layers.forEach { (layer, cells) -> add(buildJsonObject {
                put("layer", layer.decodeToString()); put("cells", cells.decodeToString())
            }) } }
        }.toString().toByteArray()
        require(envelope.size <= 64 * 1024 * 1024) { "Release metadata exceeds local snapshot capacity" }
        val verified = decode(envelope)
        disk.write(snapshot, envelope)
        return verified
    }

    @Synchronized fun lastVerified(): VerifiedRelease? = if (snapshot.exists()) decode(snapshot.boundedBytes(64 * 1024 * 1024)) else null
    fun refreshOrInstalled(): VerifiedRelease? = try { refresh() } catch (_: Exception) { lastVerified() }

    fun decode(bytes: ByteArray): VerifiedRelease {
        val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        val release = Release.parse(root.getValue("pointer").jsonPrimitive.content.toByteArray())
        val layers = root.getValue("layers").jsonArray
        require(layers.size == release.layers.size)
        val indices = release.layers.zip(layers).map { (ref, item) ->
            val o = item.jsonObject
            val layerBytes = o.getValue("layer").jsonPrimitive.content.toByteArray().also { verify(it, ref.json.blob) }
            val layer = Layer.parse(layerBytes, release.id, ref.id)
            val cells = o.getValue("cells").jsonPrimitive.content.toByteArray().also { verify(it, layer.index.blob) }
            CellIndex.parse(cells, layer)
        }
        return VerifiedRelease(release, indices, bytes)
    }

    private fun fetch(path: String, cap: Int): ByteArray = transport.get(path, emptyMap()).use { r ->
        require(r.status == 200 && r.header("Content-Encoding") == null)
        val length = r.header("Content-Length")?.toLongOrNull()
        require(length == null || length in 1..cap.toLong())
        val out = java.io.ByteArrayOutputStream()
        r.body.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                require(out.size().toLong() + n <= cap); out.write(buffer, 0, n)
            }
        }
        out.toByteArray().also { require(length == null || it.size.toLong() == length) }
    }
}
internal fun verify(bytes: ByteArray, blob: Blob) {
    require(bytes.size.toLong() == blob.bytes && sha256(bytes) == blob.sha256) { "Metadata integrity mismatch" }
}
