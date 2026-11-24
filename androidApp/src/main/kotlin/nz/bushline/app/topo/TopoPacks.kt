package nz.bushline.app.topo

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The vector Topo packs: one for Topo50 and one for Topo250, each a single immutable file on Bushline's
 * server that the map reads a tile at a time, by range request. This finds the current packs, keeps their
 * headers so the map starts without the network, and keeps the tile blocks it has read on disk. Blocks that
 * offline areas keep ([pins]) are read before that cache.
 */
class TopoPacks(
    private val root: File, private val cache: File, private val origin: String?, private val http: () -> OkHttpClient,
    private val scope: CoroutineScope, private val budgetBytes: Long = 512L shl 20, private val pins: TopoPins? = null,
) {
    /** `current.json` on the server; its other fields are for other clients. */
    data class Pointer(val url: String, val bytes: Long, val built: String?, val maxUpp: Double?) {
        /** The pack's file name, which names its content: packs are immutable. */
        val name: String get() = url.substringAfterLast('/')

        companion object {
            fun parse(text: String): Pointer {
                val o = Json.parseToJsonElement(text).jsonObject
                fun field(key: String) = (o[key] as? JsonPrimitive)
                return Pointer(field("url")?.takeIf { it.isString }?.content ?: throw IOException("pointer has no url"), field("bytes")?.longOrNull ?: 0,
                    field("built")?.takeIf { it.isString }?.content, field("maxUpp")?.doubleOrNull)
            }
        }
    }

    class Pack(val slot: Int, val pointer: Pointer, val head: ByteArray)

    private val newest = MutableStateFlow<List<Pack>>(emptyList())
    /** The newest packs known, main first: what offline areas download. */
    val latest = newest.asStateFlow()
    private val state = MutableStateFlow<List<Pack>>(emptyList())
    /**
     * The packs to draw, main first; empty until one is known. Normally [latest]; while the server is out of
     * reach, a slot whose newest pack no offline area keeps draws an older pack one does.
     */
    val packs = state.asStateFlow()
    private val written = AtomicLong()
    private val failures = AtomicInteger()
    @Volatile private var unreachable = false
    private val keptPacks = ConcurrentHashMap<String, Pack>()

    init { pins?.onChange = { scope.launch(Dispatchers.IO) { publish() } } }

    fun start() {
        scope.launch(Dispatchers.IO) {
            // What the last launch knew first, so the map draws at once and without a network.
            newest.value = nz.bushline.app.Perf.span("topo.kept") { SLOTS.mapIndexedNotNull { slot, file -> kept(slot, file) } }
            publish()
            nz.bushline.app.Perf.mark("topo.packs")
            if (origin != null) refresh()
            trim()
        }
    }

    /** After the network returns: if the server was out of reach, look again, so the newest packs draw. */
    fun recheck() { if (unreachable && origin != null) scope.launch(Dispatchers.IO) { refresh() } }

    @Synchronized private fun publish() {
        val latest = newest.value
        val drawn = if (!unreachable || pins == null) latest else {
            val choice = offlineChoice(latest.associate { it.slot to it.pointer.name }, pins.keptPacks())
            choice.toSortedMap().mapNotNull { (slot, name) ->
                latest.firstOrNull { it.pointer.name == name } ?: keptPacks[name] ?: pins.pack(name)?.also { keptPacks[name] = it }
                    ?: latest.firstOrNull { it.slot == slot }
            }
        }
        if (drawn.map { it.pointer.name } != state.value.map { it.pointer.name }) state.value = drawn
    }

    /** A request either reached the server or did not; a few misses in a row mean it is out of reach. */
    private fun reached(ok: Boolean) {
        val now = if (ok) { failures.set(0); false } else unreachable || failures.incrementAndGet() >= UNREACHABLE_AFTER
        if (now != unreachable) { unreachable = now; if (pins != null) scope.launch(Dispatchers.IO) { publish() } }
    }

    /** Looks for newer packs; the ones on show stay until a new one's header is in. */
    fun refresh() {
        val fresh = SLOTS.mapIndexedNotNull { slot, file ->
            runCatching { fetched(slot, file) }.onFailure { Log.w(TAG, "Topo pointer $file not read: ${it.message}") }.getOrNull()
                ?: newest.value.firstOrNull { it.slot == slot }
        }
        if (fresh.map { it.pointer.name } != newest.value.map { it.pointer.name }) newest.value = fresh
        publish()
        // Blocks of packs no longer current are never read again.
        val live = (fresh + state.value).map { it.pointer.name }.toSet()
        cache.listFiles()?.filter { it.isDirectory && it.name !in live }?.forEach { it.deleteRecursively() }
    }

    private fun kept(slot: Int, file: String): Pack? = runCatching {
        val pointer = Pointer.parse(File(root, file).readText()).takeIf(::valid) ?: return null
        // A header cut short (the phone died mid-write) is fetched again rather than trusted.
        Pack(slot, pointer, File(root, pointer.name + ".head").readBytes().also { if (it.size < checkHead(it)) return null })
    }.getOrNull()

    private fun fetched(slot: Int, file: String): Pack {
        val text = get("/topo/$file", null).decodeToString()
        val pointer = Pointer.parse(text).also { if (!valid(it)) throw IOException("unexpected pack address") }
        newest.value.firstOrNull { it.slot == slot && it.pointer.name == pointer.name }?.let { return it }
        var head = get(pointer.url, 0L until HEAD_GUESS)
        val length = checkHead(head)
        head = if (length <= head.size) head.copyOf(length) else get(pointer.url, 0L until length).also { if (it.size != length) throw IOException("short pack header") }
        root.mkdirs()
        replace(File(root, pointer.name + ".head"), head)
        replace(File(root, file), text.encodeToByteArray())
        root.listFiles { f -> f.name.endsWith(".head") && f.name != pointer.name + ".head" && f.name.startsWith(pointer.name.substringBefore("-20")) }?.forEach { it.delete() }
        return Pack(slot, pointer, head)
    }

    /** Only a pack file directly under /topo/ on Bushline's own origin is ever read. */
    private fun valid(p: Pointer) = ADDRESS.matches(p.url)

    /** The header's length, from a pack's first bytes. */
    private fun checkHead(head: ByteArray): Int {
        if (head.size < 12 || String(head, 0, 8, Charsets.US_ASCII) != "TOPOPACK") throw IOException("not a topo pack")
        val length = ByteBuffer.wrap(head, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (length !in 12..MAX_HEAD) throw IOException("unreasonable pack header")
        return length
    }

    /**
     * A byte range of a pack, for an offline area. Its HTTP errors read like the area transfer's own, and a server
     * that ignores Range is refused rather than read whole.
     */
    fun range(url: String, range: LongRange): ByteArray = try {
        get(url, range, partial = true)
    } catch (e: HttpError) {
        error("Object HTTP ${e.code}")
    }

    private class HttpError(val code: Int) : IOException("HTTP $code")

    private fun get(path: String, range: LongRange?, partial: Boolean = false): ByteArray {
        val origin = origin ?: throw IOException("no API origin")
        val request = Request.Builder().url(origin + path).apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }.build()
        val call = try { http().newCall(request).execute() } catch (e: IOException) { reached(false); throw e }
        reached(true)
        call.use { response ->
            if (!response.isSuccessful || (partial && response.code != 206)) throw HttpError(response.code)
            val bytes = response.body?.bytes() ?: throw IOException("empty response")
            // A server that ignores Range sends the whole file from the start.
            return if (range != null && response.code == 200) bytes.copyOfRange(range.first.toInt(), minOf(bytes.size.toLong(), range.last + 1).toInt()) else bytes
        }
    }

    /**
     * One tile's compressed block: from disk when it has been read before, else from the server. Null when it
     * cannot be had now; the layer asks again when told to retry.
     */
    fun block(slot: Int, level: Int, tx: Int, ty: Int, offset: Long, length: Int): ByteArray? {
        val pack = state.value.firstOrNull { it.slot == slot } ?: return null
        if (length !in 1..MAX_BLOCK || offset < 0) return null
        pins?.block(pack.pointer.name, level, tx, ty, length)?.let { return it }
        val file = File(File(cache, pack.pointer.name), "$level/${tx}_$ty")
        if (file.length() == length.toLong()) runCatching { return file.readBytes().also { touch(file) } }
        return try {
            // Only a true partial response: a portal page or a server ignoring Range must not be kept as a tile.
            get(pack.pointer.url, offset until offset + length, partial = true).takeIf { it.size == length }?.also { bytes ->
                runCatching { file.parentFile?.mkdirs(); replace(file, bytes) }
                if (written.addAndGet(length.toLong()) > budgetBytes / 8) { written.set(0); scope.launch(Dispatchers.IO) { trim() } }
            }
        } catch (e: IOException) {
            null
        }
    }

    /** A read marks a block as wanted, at most once an hour: the oldest go first when the cache is full. */
    private fun touch(file: File) {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > 3_600_000) file.setLastModified(now)
    }

    private fun replace(file: File, bytes: ByteArray) {
        val temp = File(file.path + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) { temp.delete(); throw IOException("could not write ${file.name}") }
    }

    /** Keeps the blocks on disk within the budget, dropping those read longest ago. */
    @Synchronized private fun trim() {
        val files = cache.walkTopDown().filter { it.isFile }.map { Triple(it, it.length(), it.lastModified()) }.toList()
        var total = files.sumOf { it.second }
        if (total <= budgetBytes) return
        for ((file, size, _) in files.sortedBy { it.third }) {
            if (total <= budgetBytes * 3 / 4) break
            if (file.delete()) total -= size
        }
    }

    companion object {
        private const val TAG = "TopoPacks"
        /** Pointer files, by slot: Topo50 (TopoNative.MAIN), then Topo250 (TopoNative.OVERVIEW). */
        private val SLOTS = listOf("current.json", "topo250.json")
        private val ADDRESS = Regex("/topo/[A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.tpk")
        /** More than a national pack's header, so one request usually reads it all. */
        private const val HEAD_GUESS = 256L shl 10
        private const val MAX_HEAD = 8 shl 20
        private const val MAX_BLOCK = 64 shl 20
        private const val UNREACHABLE_AFTER = 3

        /**
         * Per slot, the pack to draw while the server is out of reach: the newest unless no area keeps it and an
         * area keeps an older one (then the newest such). One pack per slot, so an area still on an older pack
         * than another area's goes blank offline until it is updated.
         */
        internal fun offlineChoice(latest: Map<Int, String>, kept: List<TopoPins.Kept>): Map<Int, String> {
            val keptNames = kept.map { it.name }.toSet()
            return (latest.keys + kept.map { it.slot }).associateWith { slot ->
                latest[slot]?.takeIf { it in keptNames }
                    ?: kept.filter { it.slot == slot }.maxWithOrNull(compareBy({ it.built.orEmpty() }, { it.name }))?.name
                    ?: latest.getValue(slot)
            }
        }
    }
}
