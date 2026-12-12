package nz.bushline.app.offline

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import nz.bushline.app.download.sha256
import nz.bushline.app.imagery.PmTilesIndex
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.TileSlice
import nz.bushline.shared.tileapi.TileReceipt
import nz.bushline.shared.tileapi.TileLayer
import nz.bushline.shared.tileapi.TileWindow
import nz.bushline.shared.tileapi.Tile
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The immutable tile endpoint supplies the length and SHA-256 on HEAD. Ask only
 * for selected layers after the area frame settles. If an origin lacks these
 * validators the existing archive quote remains available.
 */
internal class TileProbe(private val origin: String?, private val connected: () -> Boolean = { true }) {
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(4, TimeUnit.SECONDS).build()
    }
    private val requests = Semaphore(4)
    private data class Answer(val blob: Blob?)
    private val cache = object : LinkedHashMap<String, Answer>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Answer>?) = size > 512
    }

    private data class Page(val archive: Blob, val number: Long)
    private val pages = object : LinkedHashMap<Page, TileInfoPage>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Page, TileInfoPage>?) = size > 160
    }

    // These are references to active receipts, not another per-tile cache.
    // Drop them when a map is removed or an unfinished download discarded.
    @Volatile var retained: List<TileReceipt> = emptyList()

    /** Reuse exact addresses (including holes) in kept maps and pending
     * downloads. A selection inside them can be priced while offline. */
    suspend fun measure(window: TileWindow, index: CellIndex? = null): TileReceipt? {
        val kept = retained.filter { it.layer == window.layer && it.release == window.release }
        kept.firstNotNullOfOrNull { it.forWindow(window) }?.let { if (index == null || it.matches(index)) return it }
        return try {
            withTimeoutOrNull(7000L) {
                if (window.tiles.size > TileWindow.LIMIT) return@withTimeoutOrNull index?.let { batch(window, it, kept) }
                val parts = linkedMapOf<Tile, Blob?>()
                val missing = window.tiles.filter { t ->
                    val set = kept.firstOrNull { t in it.parts }
                    if (set != null) parts[t] = set.parts[t]
                    set == null
                }
                parts.putAll(missing.map { t -> async { t to lookup(window.layer, window.release, t).blob } }.awaitAll())
                TileReceipt(window.layer, window.release, window.archives, parts)
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private suspend fun batch(window: TileWindow, index: CellIndex, kept: List<TileReceipt>): TileReceipt? {
        val parts = linkedMapOf<Tile, Blob?>()
        val slices = mutableMapOf<Tile, TileSlice>()
        val required = linkedMapOf<Page, MutableList<Pair<Tile, Long>>>()
        for (tile in window.tiles) {
            val parent = TileWindow.parent(index, tile) ?: return null
            val saved = kept.firstOrNull { tile in it.parts && (it.parts[tile] == null || it.slices[tile]?.archive == parent) }
            if (saved != null) {
                parts[tile] = saved.parts[tile]
                saved.slices[tile]?.let { slices[tile] = it }
                continue
            }
            val id = PmTilesIndex.tileId(tile.z, tile.x.toLong(), tile.y.toLong())
            val key = Page(parent, id ushr 6)
            required.getOrPut(key) { mutableListOf() }.add(tile to id)
            if (required.size > TileWindow.LIMIT) return null
        }
        val ready = coroutineScope {
            required.keys.map { key -> async { key to page(key) } }.awaitAll()
        }
        for ((key, table) in ready) {
            for ((tile, id) in required.getValue(key)) {
                val row = table.find(id)
                parts[tile] = row?.first
                if (row != null) slices[tile] = row.second
            }
        }
        if (slices.isEmpty()) return null
        return TileReceipt(window.layer, window.release, window.archives, parts, slices)
    }

    private suspend fun page(key: Page): TileInfoPage {
        synchronized(pages) { pages[key] }?.let { return it }
        return requests.withPermit {
            synchronized(pages) { pages[key] }?.let { return@withPermit it }
            if (origin == null) throw IOException("No API origin")
            val url = "$origin/v1/i/${key.archive.sha256}/${key.number}"
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
            val page = send(request) { response ->
                val size = response.header("Content-Length")?.toLongOrNull() ?: -1L
                if (response.code != 200 || size !in TileInfoPage.HEADER.toLong()..TileInfoPage.MAX_BYTES.toLong() ||
                    response.header("Content-Encoding") != null || response.header("Content-Type") != TileInfoPage.MIME)
                    throw IOException("No tile index page")
                val bytes = response.body?.bytes() ?: throw IOException("Missing tile index page")
                if (bytes.size.toLong() != size || response.header("ETag") != "\"sha256-${sha256(bytes)}\"")
                    throw IOException("Tile index verification failed")
                TileInfoPage(key.archive, key.number, bytes)
            }
            synchronized(pages) { pages[key] = page }
            page
        }
    }

    private suspend fun <T> send(request: Request, decode: (Response) -> T) = suspendCancellableCoroutine<T> { waiting ->
        if (!connected()) {
            waiting.resumeWith(Result.failure(IOException("No network")))
            return@suspendCancellableCoroutine
        }
        val call = http.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWith(Result.failure(e))
            override fun onResponse(call: Call, response: Response) {
                waiting.resumeWith(runCatching { response.use(decode) })
            }
        })
    }

    private suspend fun lookup(layer: TileLayer, release: String, tile: Tile): Answer {
        val key = layer.path(release, tile)
        synchronized(cache) { cache[key] }?.let { return it }
        return requests.withPermit {
            synchronized(cache) { cache[key] }?.let { return@withPermit it }
            if (origin == null) throw IOException("No API origin")
            val request = Request.Builder().url(origin + key).head().header("Accept-Encoding", if (layer.compression == "gzip") "gzip" else "identity").build()
            val result = send(request) { it.answer(layer) }
            synchronized(cache) { cache[key] = result }
            result
        }
    }

    private fun Response.answer(layer: TileLayer): Answer {
        if (code == 204) return Answer(null)
        val hash = header("ETag")?.let { ETAG.matchEntire(it)?.groupValues?.get(1) }
        val bytes = header("Content-Length")?.toLongOrNull()
        if (code != 200 || header("Content-Encoding") != layer.compression.takeUnless { it == "none" } ||
            header("Content-Type")?.substringBefore(';') != layer.mime ||
            hash == null || bytes == null || bytes !in 1L..TileWindow.MAX_BYTES) throw IOException("Unverified map tile")
        return Answer(Blob(hash, bytes))
    }

    private companion object { val ETAG = Regex(""""sha256-([a-f0-9]{64})"""") }
}
