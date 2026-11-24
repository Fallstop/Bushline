package nz.bushline.app.topo

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The walking network: every road and track as one graph a leg can be routed over, in a single immutable
 * file on Bushline's server (toporender/NETWORK.md). Like the Topo packs it is read a tile at a time by
 * range request, and tiles once read are kept for good. The whole country is about 18 MB, so a phone that
 * keeps an offline area, or is on a network that is not metered, fetches all of it once ([keepAll]): a leg
 * must still route in the hills.
 */
class WalkNetwork(
    private val root: File, private val origin: String?, private val http: () -> OkHttpClient, private val scope: CoroutineScope,
    /** Whether fetching the whole file unasked would cost the user nothing. */
    private val unmetered: () -> Boolean = { false },
) {
    /** What the pointer says: where the file is, and its size and SHA-256 when it gives them. */
    internal data class Address(val url: String, val name: String, val bytes: Long, val sha256: String?)
    private class Net(val at: Address, val head: ByteArray) { val name get() = at.name; val url get() = at.url }

    private val current = MutableStateFlow<String?>(null)
    /** The network's file name once one is known, which names its content; null until then. */
    val name = current.asStateFlow()
    @Volatile private var net: Net? = null
    private var handle = 0L
    private var opened: Net? = null
    @Volatile private var wanted = false
    /** This launch has looked for the pointer, so [net] is the network to keep whole. */
    @Volatile private var looked = false
    /** After a tile could not be fetched, the server is not asked again until then: a leg must not wait on it twice. */
    @Volatile private var downUntil = 0L
    private val fetching = java.util.concurrent.atomic.AtomicBoolean()

    fun start() {
        scope.launch(Dispatchers.IO) {
            kept()?.let(::use)
            if (origin != null) runCatching { fetched() }.onSuccess(::use).onFailure { Log.w(TAG, "Network pointer not read: ${it.message}") }
            looked = true
            if (wanted || runCatching(unmetered).getOrDefault(false)) whole()
        }
    }

    /**
     * Fetches the whole network in the background, once, so legs route anywhere without a signal. Asked
     * before the pointer has been looked for, it waits for that: the network on the phone may be about to
     * be replaced, and fetching it would be 18 MB for nothing.
     */
    fun keepAll() {
        wanted = true
        if (looked) scope.launch(Dispatchers.IO) { whole() }
    }

    /** The whole file, if this phone has all of it. */
    private fun kept(n: Net): File? = File(root, n.name).takeIf { it.isFile && it.length() == n.at.bytes }

    private fun whole() {
        val n = net ?: return
        if (origin == null || n.at.bytes <= 0 || n.at.sha256 == null || kept(n) != null || !fetching.compareAndSet(false, true)) return
        val temp = File(root, n.name + ".part")
        try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            http().newCall(Request.Builder().url(origin + n.url).build()).execute().use { response ->
                val body = response.body?.takeIf { response.code == 200 } ?: throw IOException("HTTP ${response.code}")
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 shl 10)
                    body.byteStream().use { input ->
                        while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read); out.write(buffer, 0, read) }
                    }
                }
            }
            if (temp.length() != n.at.bytes || digest.digest().joinToString("") { "%02x".format(it) } != n.at.sha256) throw IOException("the file is not what the pointer names")
            // The first builds kept their tiles in a directory of this name.
            File(root, n.name).takeIf { it.isDirectory }?.deleteRecursively()
            if (!temp.renameTo(File(root, n.name))) throw IOException("could not keep ${n.name}")
            // Every tile is in the file now.
            File(root, n.name + TILES).deleteRecursively()
        } catch (e: IOException) {
            Log.w(TAG, "Whole network not fetched: ${e.message}")
        } finally {
            temp.delete()
            fetching.set(false)
        }
    }

    private fun use(n: Net) {
        if (net?.name == n.name) return
        net = n
        current.value = n.name
        // A network no longer current is never read again.
        val live = setOf(POINTER, n.name, n.name + TILES, n.name + ".head")
        root.listFiles()?.filter { it.name !in live }?.forEach { it.deleteRecursively() }
    }

    /**
     * The leg from [from] to [to] along the network, or null when the network cannot answer now (none is
     * known, this build has no router, or a tile it needs is neither on the phone nor reachable). May block.
     */
    fun leg(from: LatLon, to: LatLon): Leg? =
        (ask({ NetNative.begin(it, from.lat, from.lon, to.lat, to.lon) }, NetNative::step) as? NetWire.Way)?.leg(from, to)

    /** [p] moved onto the network if a line lies within [within] metres, else [p]. May block. */
    fun snap(p: LatLon, within: Double): LatLon = (ask({}) { NetNative.snap(it, p.lat, p.lon, within) } as? NetWire.Place)?.at ?: p

    /** Runs [step] until it stops asking for tiles; one question at a time, as the native side keeps one search. */
    @Synchronized private fun ask(begin: (Long) -> Unit, step: (Long) -> ByteArray?): NetWire? {
        val n = net ?: return null
        val h = handleFor(n).takeIf { it != 0L } ?: return null
        begin(h)
        repeat(MOST_ROUNDS) {
            when (val answer = NetWire.parse(step(h))) {
                is NetWire.Need -> for (t in answer.tiles) {
                    val bytes = block(n, t) ?: return null
                    if (!NetNative.insert(h, t.tile, bytes)) { File(File(root, n.name + TILES), t.tile.toString()).delete(); return null }
                }
                else -> return answer
            }
        }
        return null
    }

    private fun handleFor(n: Net): Long {
        if (opened !== n) {
            if (handle != 0L) NetNative.close(handle)
            // A build whose library predates the router has no such function.
            handle = try { NetNative.open(n.head) } catch (e: UnsatisfiedLinkError) { 0L }
            opened = n
        }
        return handle
    }

    private fun block(n: Net, t: NetWire.Block): ByteArray? {
        if (t.length !in 1..MAX_BLOCK || t.offset < 0) return null
        kept(n)?.let { whole ->
            runCatching { return java.io.RandomAccessFile(whole, "r").use { f -> f.seek(t.offset); ByteArray(t.length).also(f::readFully) } }
        }
        val file = File(File(root, n.name + TILES), t.tile.toString())
        if (file.length() == t.length.toLong()) runCatching { return file.readBytes() }
        if (System.nanoTime() < downUntil) return null
        return try {
            // Only a true partial response: a portal page or a server ignoring Range must not be kept as a tile.
            get(n.url, t.offset until t.offset + t.length, partial = true).takeIf { it.size == t.length }?.also { bytes ->
                runCatching { file.parentFile?.mkdirs(); replace(file, bytes) }
            }
        } catch (e: IOException) {
            downUntil = System.nanoTime() + RETRY_NANOS
            null
        }
    }

    private fun kept(): Net? = runCatching {
        val at = address(File(root, POINTER).readText()) ?: return null
        Net(at, File(root, "${at.name}.head").readBytes().also { if (it.size < headLength(it)) return null })
    }.getOrNull()

    private fun fetched(): Net {
        val text = get("/topo/$POINTER", null).decodeToString()
        val at = address(text) ?: throw IOException("unexpected network address")
        val (url, name) = at.url to at.name
        net?.takeIf { it.name == name }?.let { return it }
        var head = get(url, 0L until HEAD_GUESS)
        val length = headLength(head)
        head = if (length <= head.size) head.copyOf(length) else get(url, 0L until length).also { if (it.size != length) throw IOException("short network header") }
        root.mkdirs()
        replace(File(root, "$name.head"), head)
        replace(File(root, POINTER), text.encodeToByteArray())
        return Net(at, head)
    }

    private fun get(path: String, range: LongRange?, partial: Boolean = false): ByteArray {
        val origin = origin ?: throw IOException("no API origin")
        val request = Request.Builder().url(origin + path).apply { range?.let { header("Range", "bytes=${it.first}-${it.last}") } }.build()
        http().newCall(request).execute().use { response ->
            if (!response.isSuccessful || (partial && response.code != 206)) throw IOException("HTTP ${response.code}")
            val bytes = response.body?.bytes() ?: throw IOException("empty response")
            // A server that ignores Range sends the whole file from the start.
            return if (range != null && response.code == 200) bytes.copyOfRange(range.first.toInt(), minOf(bytes.size.toLong(), range.last + 1).toInt()) else bytes
        }
    }

    private fun replace(file: File, bytes: ByteArray) {
        val temp = File(file.path + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) { temp.delete(); throw IOException("could not write ${file.name}") }
    }

    companion object {
        private const val TAG = "WalkNetwork"
        private const val POINTER = "network.json"
        /** The directory of tiles read one at a time, beside where the whole file goes. */
        private const val TILES = ".tiles"
        private val URL = Regex("\"url\"\\s*:\\s*\"(/topo/([A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.tnk))\"")
        private val BYTES = Regex("\"bytes\"\\s*:\\s*(\\d{1,12})")
        private val SHA256 = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"")
        /** More than a national network's header, so one request reads it all. */
        private const val HEAD_GUESS = 64L shl 10
        private const val MAX_HEAD = 4 shl 20
        private const val MAX_BLOCK = 16 shl 20
        /** Rounds of "these tiles first" one question may take; a leg across the country needs a few dozen. */
        private const val MOST_ROUNDS = 400
        private const val RETRY_NANOS = 20_000_000_000L

        /** The network's address and file name from the pointer: only a file directly under /topo/ on Bushline's own origin. */
        internal fun address(pointer: String): Address? = URL.find(pointer)?.let {
            Address(it.groupValues[1], it.groupValues[2], BYTES.find(pointer)?.groupValues?.get(1)?.toLong() ?: 0, SHA256.find(pointer)?.groupValues?.get(1))
        }

        /** The header's length, from a network file's first bytes. */
        internal fun headLength(head: ByteArray): Int {
            if (head.size < 12 || String(head, 0, 8, Charsets.US_ASCII) != "TOPONETW") throw IOException("not a walking network")
            return ByteBuffer.wrap(head, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int.also { if (it !in 12..MAX_HEAD) throw IOException("unreasonable network header") }
        }
    }
}
