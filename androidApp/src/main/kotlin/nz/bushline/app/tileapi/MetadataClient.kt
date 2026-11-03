package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.app.download.*
import nz.bushline.shared.tileapi.*
import java.io.File

data class VerifiedRelease(val release: Release, val indices: List<CellIndex>, val snapshot: ByteArray,
    val datasets: List<VerifiedDataset> = emptyList())

/** A descriptor whose exact bytes matched the release pointer; its files are fetched separately. */
class VerifiedDataset(val dataset: Dataset, val descriptor: ByteArray)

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
        // Datasets are optional reference data: one this build cannot verify or read is skipped, so it
        // never holds back layer updates.
        val datasets = release.datasets.mapNotNull { ref ->
            try {
                ref.id to fetch(ref.json.url, JSON_LIMIT).also { verify(it, ref.json.blob); Dataset.parse(it, ref.id, ref.json.blob.sha256) }
            } catch (e: Exception) {
                android.util.Log.w("MetadataClient", "Skipping dataset ${ref.id} of ${release.id}", e)
                null
            }
        }
        val envelope = buildJsonObject {
            put("pointer", pointer.decodeToString())
            putJsonArray("layers") { layers.forEach { (layer, cells) -> add(buildJsonObject {
                put("layer", layer.decodeToString()); put("cells", cells.decodeToString())
            }) } }
            putJsonArray("datasets") { datasets.forEach { (id, bytes) -> add(buildJsonObject {
                put("id", id); put("descriptor", bytes.decodeToString())
            }) } }
        }.toString().toByteArray()
        require(envelope.size <= 64 * 1024 * 1024) { "Release metadata exceeds local snapshot capacity" }
        val verified = decode(envelope)
        // A local write failure is the phone's, not the server's; callers tell the two apart by type.
        try { disk.write(snapshot, envelope) } catch (e: java.io.IOException) { throw IllegalStateException("Could not store release metadata", e) }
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
        // Descriptors are absent for datasets skipped at refresh and in snapshots written before datasets existed.
        val stored = root["datasets"]?.jsonArray?.associate { item ->
            item.jsonObject.let { it.getValue("id").jsonPrimitive.content to it.getValue("descriptor").jsonPrimitive.content }
        }.orEmpty()
        val datasets = release.datasets.mapNotNull { ref ->
            stored[ref.id]?.toByteArray()?.let { b ->
                verify(b, ref.json.blob); VerifiedDataset(Dataset.parse(b, ref.id, ref.json.blob.sha256), b)
            }
        }
        return VerifiedRelease(release, indices, bytes, datasets)
    }

    private fun fetch(path: String, cap: Int): ByteArray = transport.get(path, emptyMap()).use { r ->
        // An HTTP failure is the server's, unlike a malformed or tampered body, so it surfaces as I/O.
        if (r.status != 200) throw java.io.IOException("Metadata HTTP ${r.status}")
        require(r.header("Content-Encoding") == null)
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
