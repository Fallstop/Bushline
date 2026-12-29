package nz.bushline.app.search

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import nz.bushline.app.Perf
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.search.Gazetteer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class PlaceCatalog(val revision: String, val attribution: String, val index: Gazetteer)

/** There is one complete, private, checksummed file. A bad update cannot displace the previous search. */
internal class PlaceFile(private val file: File, private val disk: DurableFiles = DurableFiles()) {
    fun save(catalog: PlaceCatalog) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes, 64 * 1024).buffered(64 * 1024)).use { out ->
            fun text(s: String) {
                val raw = s.encodeToByteArray()
                out.writeInt(raw.size)
                out.write(raw)
            }
            out.writeInt(VERSION)
            text(catalog.revision)
            text(catalog.attribution)
            catalog.index.write(out::writeInt, ::text) { values ->
                words(values.size) { buffer, start, n ->
                    buffer.asIntBuffer().put(values, start, n)
                    out.write(buffer.array(), 0, n * 4)
                }
            }
        }
        require(bytes.size() <= MAX_BYTES)
        disk.write(file, bytes.toByteArray())
    }

    /** A version hint only. Never publish a partially read index, even if this succeeds. */
    fun revision(): String? {
        if (!file.isFile) return null
        require(file.length() in 1..MAX_BYTES.toLong())
        return file.inputStream().use { raw ->
            DataInputStream(GZIPInputStream(raw, 4096)).use { input ->
                require(input.readInt() in 1..VERSION)
                val n = input.readInt().also { require(it in 1..4096) }
                ByteArray(n).also(input::readFully).decodeToString(throwOnInvalidSequence = true)
            }
        }
    }

    /** Names kept under older search rules get new keys here, as an updated app may first open far from a network. */
    fun load(): PlaceCatalog? {
        if (!file.isFile) return null
        require(file.length() in 1..MAX_BYTES.toLong())
        var version = VERSION
        val kept = file.inputStream().use { raw ->
            DataInputStream(GZIPInputStream(raw, 64 * 1024).buffered(64 * 1024)).use { input ->
                var budget = MAX_BYTES
                fun text(): String {
                    val n = input.readInt()
                    require(n in 0..budget)
                    budget -= n
                    // UTF-8 comes from our own encoder. Gzip verifies the entire stream before
                    // publication. Android's String constructor decodes it without a CharBuffer.
                    return String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
                }
                version = input.readInt().also { require(it in 1..VERSION) }
                val revision = text()
                val credit = text()
                val index = Gazetteer.read(input::readInt, ::text) { count ->
                    val rows = IntArray(count)
                    words(count) { buffer, start, n ->
                        input.readFully(buffer.array(), 0, n * 4)
                        buffer.asIntBuffer().get(rows, start, n)
                    }
                    rows
                }
                // Force the gzip CRC check before publishing any rows.
                require(input.read() == -1)
                PlaceCatalog(revision, credit, index)
            }
        }
        if (version == VERSION) return kept
        return PlaceCatalog(kept.revision, kept.attribution, kept.index.rekeyed()).also { runCatching { save(it) } }
    }

    /** Big-endian like DataInput, in blocks to avoid boxing and four stream reads per cell. */
    private inline fun words(count: Int, transfer: (ByteBuffer, Int, Int) -> Unit) {
        val chunk = minOf(count, 16 * 1024)
        val buffer = ByteBuffer.allocate(chunk * 4)
        for (start in 0 until count step chunk) {
            transfer(buffer, start, minOf(count - start, chunk))
        }
    }

    private companion object {
        /** Of the layout and of the keys in it: raise it when [nz.bushline.shared.search.searchKey] changes. */
        const val VERSION = 2
        const val MAX_BYTES = 16 * 1024 * 1024
    }
}

/** Optional and independent of the map. Wait for DOC, keep names offline, retry failed installs on refresh. */
class PlaceRepository(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val releases: Flow<VerifiedRelease?>,
    private val store: DatasetStore,
    private val after: Flow<Boolean>,
    file: File,
) {
    private val disk = PlaceFile(file)
    private val current = MutableStateFlow<PlaceCatalog?>(null)
    val catalog = current.asStateFlow()
    private val loading = MutableStateFlow(true)
    val busy = loading.asStateFlow()

    private val needed = MutableStateFlow(false)

    /** Prewarm as the sheet opens, before the first letter. Map-only launches use no search heap. */
    fun request() { needed.value = true }

    fun start() {
        scope.launch(io) {
            after.first { it }
            var installed = runCatching { disk.revision() }.getOrNull()
            // Keep a current, verified index on disk even if no search is ever made online.
            releases.combine(needed) { release, open -> release to open }.collect { (release, open) ->
                if (open && current.value == null && installed != null) {
                    try {
                        current.value = Perf.span("places.open") { disk.load() }
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot reopen place names", e)
                    }
                    installed = current.value?.revision
                }
                val d = release?.datasets?.firstOrNull { it.dataset.id == "places" }?.dataset
                val f = d?.file("places")
                if (d != null && f != null && installed != d.revision) {
                    loading.value = true
                    try {
                        val bytes = store.verifiedContent(f)
                        val index = Perf.span("places.build") { Gazetteer.build(bytes, f.features) }
                        val fresh = PlaceCatalog(d.revision, d.attribution, index)
                        Perf.span("places.save") { disk.save(fresh) }
                        installed = fresh.revision
                        if (needed.value) current.value = fresh
                    } catch (e: Exception) {
                        Log.w(TAG, "Keeping the previous place names", e)
                    }
                }
                loading.value = !open && installed != null
            }
        }
    }

    private companion object { const val TAG = "PlaceRepository" }
}
