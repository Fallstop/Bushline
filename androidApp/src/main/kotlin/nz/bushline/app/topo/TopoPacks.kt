package nz.bushline.app.topo

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.sha256
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.offline.AreaGeometry
import nz.bushline.shared.tileapi.Point
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The vector Topo packs: one for Topo50 and one for Topo250, each a single immutable file on Bushline's
 * server that the map reads a tile at a time, by range request. This finds the current packs, keeps their
 * headers so the map starts without the network, and keeps the tile blocks it has read on disk. Blocks that
 * offline areas keep ([pins]) are read before that cache.
 */
class TopoPacks(
    private val root: File, private val cache: File, private val origin: String?, private val http: () -> OkHttpClient,
    private val scope: CoroutineScope, private val budgetBytes: Long = 512L shl 20, private val pins: TopoPins? = null,
    private val connected: () -> Boolean = { true },
) {
    /** `current.json` on the server; its other fields are for other clients. */
    data class Pointer(
        val url: String, val bytes: Long, val built: String?, val maxUpp: Double?,
        val headBytes: Int? = null, val headSha256: String? = null,
    ) {
        /** The pack's file name, which names its content: packs are immutable. */
        val name: String get() = url.substringAfterLast('/')

        internal fun matches(head: ByteArray): Boolean =
            head.isNotEmpty() && (headBytes == null || headBytes == head.size) &&
                (headSha256 == null || sha256(head) == headSha256)

        companion object {
            fun parse(text: String): Pointer {
                val o = Json.parseToJsonElement(text).jsonObject
                fun field(key: String) = (o[key] as? JsonPrimitive)
                return Pointer(field("url")?.takeIf { it.isString }?.content ?: throw IOException("pointer has no url"), field("bytes")?.longOrNull ?: 0,
                    field("built")?.takeIf { it.isString }?.content, field("maxUpp")?.doubleOrNull,
                    field("headBytes")?.longOrNull?.takeIf { it in 12L..MAX_HEAD.toLong() }?.toInt(),
                    field("headSha256")?.content)
            }
        }
    }

    class Pack(val slot: Int, val pointer: Pointer, val head: ByteArray) {
        // Distinguish calls made by workers still exiting after an edition change.
        val source: Int = sources.incrementAndGet()
        @Volatile var rejected = false

        /** Keep a digest locally even with older published pointers. */
        internal fun description() = buildJsonObject {
            put("slot", slot); put("url", pointer.url); put("bytes", pointer.bytes)
            pointer.built?.let { put("built", it) }
            pointer.maxUpp?.let { put("maxUpp", it) }
            put("headBytes", head.size)
            put("headSha256", pointer.headSha256 ?: sha256(head))
        }.toString().toByteArray()
        private companion object { val sources = AtomicInteger() }
    }

    private val newest = MutableStateFlow<List<Pack>>(emptyList())
    /** The newest packs known, main first: what offline areas download. */
    val latest = newest.asStateFlow()
    private val state = MutableStateFlow<List<Pack>>(emptyList())
    /**
     * The packs to draw, main first. Use [latest] online. Offline, prefer an edition
     * saved for the place under the crosshair, even if other maps have been updated.
     */
    val packs = state.asStateFlow()
    private val writeLocks = Array(16) { Any() }
    private fun writeLock(file: File) = writeLocks[file.hashCode() and 15]
    private val written = AtomicLong()
    private val failures = AtomicInteger()
    @Volatile private var unreachable = false
    private val refreshing = AtomicBoolean()
    @Volatile private var focus: LatLon? = null
    @Volatile private var saved: List<Footprint> = emptyList()

    internal data class Footprint(val ring: List<Point>, val packs: List<String>)

    /** Called on the area worker after an installation, removal or open. */
    internal fun coverage(areas: List<Footprint>) {
        if (areas == saved) return
        saved = areas
        if (unreachable) scope.launch(Dispatchers.IO) { publish() }
    }

    /** Called only at camera rest. No disk access or geometry on the UI thread. */
    internal fun centre(point: LatLon) {
        if (focus == point) return
        focus = point
        if (unreachable && saved.size > 1) scope.launch(Dispatchers.IO) { publish() }
    }

    private val retry = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val retries = retry.asSharedFlow()
    fun retryTiles() { retry.tryEmit(Unit) }

    private val keptChange = MutableStateFlow(0)
    /** Another number whenever what offline areas keep may have changed. */
    internal val keptChanges = keptChange.asStateFlow()

    init { pins?.onChange = { keptChange.update { it + 1 }; scope.launch(Dispatchers.IO) { publish(); retryTiles() } } }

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
    fun recheck() {
        if (origin != null && connected() && (unreachable || newest.value.any { it.rejected })) {
            scope.launch(Dispatchers.IO) { refresh() }
        }
    }

    /** Switch to a pinned older edition immediately when the OS reports no network. */
    fun offline() {
        if (!unreachable) {
            unreachable = true
            if (pins != null) scope.launch(Dispatchers.IO) { publish() }
        }
    }

    @Synchronized private fun publish() {
        val latest = newest.value
        val drawn = if (!unreachable || pins == null) latest else {
            val kept = pins.keptPacks()
            val point = focus
            val local = if (point == null || kept.size == kept.distinctBy { it.slot }.size) emptySet()
                else saved.filter { AreaGeometry.contains(it.ring, point) }.flatMapTo(HashSet()) { it.packs }
            val choice = offlineChoice(latest.associate { it.slot to it.pointer.name }, kept, local)
            choice.toSortedMap().mapNotNull { (slot, name) ->
                latest.firstOrNull { it.pointer.name == name && !it.rejected }
                    ?: state.value.firstOrNull { it.pointer.name == name && !it.rejected }
                    ?: pins.pack(name) ?: latest.firstOrNull { it.slot == slot }
            }
        }
        if (drawn != state.value) state.value = drawn
    }

    /** A request either reached the server or did not; a few misses in a row mean it is out of reach. */
    private fun reached(ok: Boolean) {
        val now = if (ok) { failures.set(0); false } else unreachable || failures.incrementAndGet() >= UNREACHABLE_AFTER
        if (now != unreachable) { unreachable = now; if (pins != null) scope.launch(Dispatchers.IO) { publish() } }
    }

    /** Looks for newer packs; the ones on show stay until a new one's header is in. */
    fun refresh() {
        if (!connected()) return offline()
        // The map and the offline worker both observe the same reconnect.
        if (!refreshing.compareAndSet(false, true)) return
        try { fetchLatest() } finally { refreshing.set(false) }
    }

    private fun fetchLatest() {
        val fresh = SLOTS.mapIndexedNotNull { slot, file ->
            runCatching { fetched(slot, file) }.onFailure { Log.w(TAG, "Topo pointer $file not read: ${it.message}") }.getOrNull()
                ?: newest.value.firstOrNull { it.slot == slot }
        }
        if (fresh != newest.value) newest.value = fresh
        publish()
        // Blocks of packs no longer current are never read again.
        val live = (fresh + state.value).map { it.pointer.name }.toSet()
        cache.listFiles()?.filter { it.isDirectory && it.name !in live }?.forEach { it.deleteRecursively() }
    }

    private fun kept(slot: Int, file: String): Pack? = runCatching {
        val pointer = Pointer.parse(File(root, file).boundedBytes(MAX_POINTER).decodeToString()).takeIf(::valid) ?: return null
        val head = File(root, pointer.name + ".head").boundedBytes(MAX_HEAD)
        if (head.size != checkHead(head) || !pointer.matches(head) || (pointer.headSha256 == null && !legacyIndex(head))) return null
        Pack(slot, pointer, head)
    }.getOrNull()

    private fun fetched(slot: Int, file: String): Pack {
        val text = get("/topo/$file", null).decodeToString()
        val pointer = Pointer.parse(text).also { if (!valid(it)) throw IOException("unexpected pack address") }
        newest.value.firstOrNull { it.slot == slot && it.pointer.name == pointer.name && !it.rejected }?.let { return it }
        var head = get(pointer.url, 0L until (pointer.headBytes?.toLong() ?: HEAD_GUESS))
        val length = checkHead(head)
        head = if (length <= head.size) head.copyOf(length) else get(pointer.url, 0L until length).also { if (it.size != length) throw IOException("short pack header") }
        if (!pointer.matches(head)) throw IOException("Topo header does not match its pointer")
        if (TopoNative.available && TopoNative.checkBlocks(head, emptyArray()) != 0L) throw IOException("unreadable Topo index")
        val pack = Pack(slot, pointer, head)
        root.mkdirs()
        replace(File(root, pointer.name + ".head"), head)
        replace(File(root, file), pack.description())
        root.listFiles { f -> f.name.endsWith(".head") && f.name != pointer.name + ".head" && f.name.startsWith(pointer.name.substringBefore("-20")) }?.forEach { it.delete() }
        return pack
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
    fun range(url: String, range: LongRange, client: OkHttpClient): ByteArray = try {
        get(url, range, partial = true, client = client)
    } catch (e: HttpError) {
        error("Object HTTP ${e.code}")
    }

    private class HttpError(val code: Int) : IOException("HTTP $code")

    private fun get(path: String, range: LongRange?, partial: Boolean = false, client: OkHttpClient = http()): ByteArray {
        val origin = origin ?: throw IOException("no API origin")
        val request = Request.Builder().url(origin + path).apply { range?.let { header("Range", "bytes=${it.first}-${it.last}"); header("Accept-Encoding", "identity") } }.build()
        val call = try { client.newCall(request).execute() } catch (e: IOException) { reached(false); throw e }
        reached(true)
        call.use { response ->
            if (!response.isSuccessful || (partial && response.code != 206)) throw HttpError(response.code)
            return response.packBytes(range, partial, MAX_POINTER)
        }
    }

    /**
     * One tile's compressed block: from disk when it has been read before, else from the server. Null when it
     * cannot be had now; the layer asks again when told to retry.
     */
    fun block(source: Int, level: Int, tx: Int, ty: Int, offset: Long, length: Int, localOnly: Boolean = false): ByteArray? {
        val pack = state.value.firstOrNull { it.source == source } ?: return null
        if (length !in 1..MAX_BLOCK || offset < pack.head.size || offset > Long.MAX_VALUE - length ||
            (pack.pointer.bytes > 0L && offset > pack.pointer.bytes - length)) return null
        pins?.block(pack.pointer.name, level, tx, ty, length)?.let { return it }
        val file = cached(pack.pointer.name, level, tx, ty)
        if (file.length() == length.toLong()) runCatching { return file.readBytes().also { touch(file) } }
        if (localOnly || !connected()) return null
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

    /** Only discard the bytes that actually failed decoding. A repair or a
     * different edition may have arrived since the native worker read them. */
    fun reject(source: Int, level: Int, tx: Int, ty: Int, bytes: ByteArray) {
        reject(state.value.firstOrNull { it.source == source }?.pointer?.name ?: return, level, tx, ty, bytes)
    }

    internal fun reject(pack: String, level: Int, tx: Int, ty: Int, bytes: ByteArray) {
        val file = cached(pack, level, tx, ty)
        synchronized(writeLock(file)) { file.discardMatching(bytes) }
        pins?.reject(pack, level, tx, ty, bytes)
    }

    /** Where a block of [pack] is in the cache, if it is there. */
    internal fun cached(pack: String, level: Int, tx: Int, ty: Int) = File(File(cache, pack), "$level/${tx}_$ty")

    /** A read marks a block as wanted, at most once an hour: the oldest go first when the cache is full. */
    internal fun touch(file: File) {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > 3_600_000) file.setLastModified(now)
    }

    private fun replace(file: File, bytes: ByteArray) = synchronized(writeLock(file)) {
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
        private const val MAX_POINTER = 64 shl 10
        private const val HEAD_GUESS = 256L shl 10
        internal const val MAX_HEAD = 8 shl 20
        internal const val MAX_BLOCK = 64 shl 20

        /** Older cache entries have no digest. Check their structure before
         * advertising availability or allowing them to seed a repair. */
        internal fun legacyIndex(head: ByteArray) =
            TopoNative.available && TopoNative.checkBlocks(head, emptyArray()) == 0L
        private const val UNREACHABLE_AFTER = 3

        /** Prefer the newest edition kept here, separately for each sheet.
         * Outside saved areas retain the best general offline fallback. */
        internal fun offlineChoice(latest: Map<Int, String>, kept: List<TopoPins.Kept>, local: Set<String> = emptySet()): Map<Int, String> {
            return (latest.keys + kept.map { it.slot }).associateWith { slot ->
                val saved = kept.filter { it.slot == slot }
                val candidates = saved.filter { it.name in local }.ifEmpty { saved }
                latest[slot]?.takeIf { current -> candidates.any { it.name == current } }
                    ?: candidates.maxWithOrNull(compareBy({ it.built.orEmpty() }, { it.name }))?.name
                    ?: latest.getValue(slot)
            }
        }
    }
}

/** Caller holds the same lock used to install a replacement. */
internal fun File.discardMatching(bytes: ByteArray): Boolean = runCatching {
    length() == bytes.size.toLong() && readBytes().contentEquals(bytes) && delete()
}.getOrDefault(false)
