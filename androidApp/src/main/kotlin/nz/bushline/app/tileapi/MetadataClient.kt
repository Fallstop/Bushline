package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.app.Perf
import nz.bushline.app.download.*
import nz.bushline.shared.tileapi.*
import java.io.File

data class VerifiedRelease(val release: Release, val indices: List<CellIndex>, val snapshot: ByteArray,
    val datasets: List<VerifiedDataset> = emptyList(),
    /** The server's release pointer, byte for byte, that [release] was read from. */
    val pointer: ByteArray = ByteArray(0))

/** A descriptor whose exact bytes matched the release pointer; its files are fetched separately. */
class VerifiedDataset(val dataset: Dataset, val descriptor: ByteArray)

/** Synchronous IO API. A single fsynced snapshot publishes the entire verified metadata graph. */
class MetadataClient(private val transport: DownloadTransport, private val directory: File, private val disk: DurableFiles = DurableFiles()) {
    init { check(directory.isDirectory || directory.mkdirs()) }
    private val snapshot = File(directory, "verified.json")

    @Synchronized fun refresh(): VerifiedRelease {
        val pointer = fetch("/v1/release", JSON_LIMIT)
        unchanged(pointer)?.let { return it }
        val release = Release.parse(pointer)
        val layers = parallelLayers(release.layers) { ref ->
            val bytes = fetch(ref.json.url, JSON_LIMIT).also { verify(it, ref.json.blob) }
            val layer = Layer.parse(bytes, release.id, ref.id)
            val cells = fetch(layer.index.url, INDEX_LIMIT).also { verify(it, layer.index.blob) }
            FetchedLayer(bytes, cells, CellIndex.parse(cells, layer))
        }
        // Datasets are optional reference data: one this build cannot verify or read is skipped, so it
        // never holds back layer updates.
        val datasets = release.datasets.mapNotNull { ref ->
            try {
                val bytes = fetch(ref.json.url, JSON_LIMIT).also { verify(it, ref.json.blob) }
                VerifiedDataset(Dataset.parse(bytes, ref.id, ref.json.blob.sha256), bytes)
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
            putJsonArray("datasets") { datasets.forEach { dataset -> add(buildJsonObject {
                put("id", dataset.dataset.id); put("descriptor", dataset.descriptor.decodeToString())
            }) } }
        }.toString().toByteArray()
        require(envelope.size <= 64 * 1024 * 1024) { "Release metadata exceeds local snapshot capacity" }
        // Every component was hashed and parsed above; parsing the envelope again duplicates the full graph.
        val verified = VerifiedRelease(release, layers.map { it.index }, envelope, datasets, pointer)
        synchronized(decoded) { decoded[sha256(envelope)] = lazyOf(verified) }
        // A local write failure is the phone's, not the server's; callers tell the two apart by type.
        try { disk.write(snapshot, envelope) } catch (e: java.io.IOException) { throw IllegalStateException("Could not store release metadata", e) }
        return verified
    }

    /**
     * The stored release, when the server's pointer is the one it was built from. A pointer names every layer
     * and dataset by hash, so the same pointer is the same release: fetching its descriptors and cell indices
     * again (megabytes, at every launch) could only verify once more what is stored verified. A release stored
     * without one of its datasets is fetched in full, so that dataset is tried again.
     */
    private fun unchanged(pointer: ByteArray): VerifiedRelease? = runCatching { lastVerified() }.getOrNull()
        ?.takeIf { it.pointer.contentEquals(pointer) && it.datasets.size == it.release.datasets.size }

    private data class FetchedLayer(val descriptor: ByteArray, val cells: ByteArray, val index: CellIndex)

    @Synchronized fun lastVerified(): VerifiedRelease? = if (snapshot.exists()) decode(snapshot.boundedBytes(64 * 1024 * 1024)) else null
    fun refreshOrInstalled(): VerifiedRelease? = try { refresh() } catch (_: Exception) { lastVerified() }

    private val decoded = LinkedHashMap<String, Lazy<VerifiedRelease>>()

    /**
     * Parsing and hashing a snapshot's cell indices takes long enough to notice at launch, and the same
     * bytes arrive several times: the stored release, and once more for each offline area installed
     * from it. Each distinct snapshot is decoded once, and callers that overlap wait for that one result.
     */
    fun decode(bytes: ByteArray): VerifiedRelease = decode(bytes, sha256(bytes))

    /** Shared releases are length and SHA-256 checked by the store before becoming visible. */
    internal fun decode(receipt: nz.bushline.shared.download.HostedManifest): VerifiedRelease =
        receipt.areaRelease?.let { decode(it.bytes, it.hash) } ?: decode(receipt.sourceManifestJson.encodeToByteArray())

    private fun decode(bytes: ByteArray, key: String): VerifiedRelease {
        val entry = synchronized(decoded) {
            decoded.getOrPut(key) { lazy { parse(bytes) } }.also {
                // The current release and one older one that offline areas may still be on.
                while (decoded.size > 2) decoded.remove(decoded.keys.first { k -> k != key })
            }
        }
        return try { entry.value } catch (e: Throwable) { synchronized(decoded) { decoded.remove(key, entry) }; throw e }
    }

    private fun parse(bytes: ByteArray): VerifiedRelease {
        val root = Perf.span("release.envelope") { StoredCatalogue.read(bytes) }
        val pointer = root.pointer
        val release = Release.parse(pointer)
        if (Perf.logging) Perf.mark("release.parse ${release.id} · ${bytes.size} B")
        val layers = root.layers
        require(layers.size == release.layers.size)
        // One index is most of the work, so a second worker takes the rest; more would only compete with the launch.
        val indices = parallelLayers(release.layers.zip(layers), workers = 2) { (ref, item) ->
            val layerBytes = item.descriptor.also { verify(it, ref.json.blob) }
            val layer = Layer.parse(layerBytes, release.id, ref.id)
            val cells = Perf.span("release.verify.${ref.id}") {
                item.cells.also { verify(it, layer.index.blob) }
            }
            Perf.span("release.index.${ref.id}") { CellIndex.parse(cells, layer) }
        }
        // Descriptors are absent for datasets skipped at refresh and in snapshots written before datasets existed.
        val datasets = release.datasets.mapNotNull { ref ->
            root.datasets[ref.id]?.let { b ->
                verify(b, ref.json.blob); VerifiedDataset(Dataset.parse(b, ref.id, ref.json.blob.sha256), b)
            }
        }
        return VerifiedRelease(release, indices, bytes, datasets, pointer)
    }

    /**
     * Metadata is asked for gzipped (a quarter of the bytes for a whole release) and is checked decoded: every
     * hash and length in the API describes the JSON itself. A server or proxy that answers plain is read plain.
     */
    private fun fetch(path: String, cap: Int): ByteArray = transport.get(path, mapOf("Accept-Encoding" to "gzip")).use { r ->
        // An HTTP failure is the server's, unlike a malformed or tampered body, so it surfaces as I/O.
        if (r.status != 200) throw java.io.IOException("Metadata HTTP ${r.status}")
        val coding = r.header("Content-Encoding")
        val gzip = coding != null && (coding.equals("gzip", ignoreCase = true) || coding.equals("x-gzip", ignoreCase = true))
        require(coding == null || gzip)
        val length = r.header("Content-Length")?.toLongOrNull()
        require(length == null || length in 1..cap.toLong())
        val sent = r.body.use { it.bounded(cap) }
        require(length == null || sent.size.toLong() == length)
        // Read whole before decoding, so a gzip that is whole but wrong is a bad body like any other, not the network failing.
        if (!gzip) sent else try {
            java.util.zip.GZIPInputStream(sent.inputStream()).use { it.bounded(cap) }
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Malformed gzip metadata", e)
        }
    }

    private fun java.io.InputStream.bounded(cap: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = read(buffer); if (n < 0) break
            require(out.size().toLong() + n <= cap); out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
internal fun verify(bytes: ByteArray, blob: Blob) {
    require(bytes.size.toLong() == blob.bytes && sha256(bytes) == blob.sha256) { "Metadata integrity mismatch" }
}

/** Independent layers share a few workers (and connections); descriptor/index dependencies stay sequential per layer. */
private fun <T, R> parallelLayers(items: List<T>, workers: Int = 4, load: (T) -> R): List<R> {
    if (items.isEmpty()) return emptyList()
    val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(workers, items.size))
    try {
        val pending = items.map { item -> pool.submit(java.util.concurrent.Callable { load(item) }) }
        return pending.map { future ->
            try { future.get() } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause ?: e)
            }
        }
    } finally {
        pool.shutdownNow()
    }
}
