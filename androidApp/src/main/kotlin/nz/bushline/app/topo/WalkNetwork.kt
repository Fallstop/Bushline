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
 * range request. Tiles once read are kept for good: the whole country is about 18 MB, and a leg planned
 * at home must still route in the hills.
 */
class WalkNetwork(private val root: File, private val origin: String?, private val http: () -> OkHttpClient, private val scope: CoroutineScope) {
    private class Net(val name: String, val url: String, val head: ByteArray)

    private val current = MutableStateFlow<String?>(null)
    /** The network's file name once one is known, which names its content; null until then. */
    val name = current.asStateFlow()
    @Volatile private var net: Net? = null
    private var handle = 0L
    private var opened: Net? = null

    fun start() {
        scope.launch(Dispatchers.IO) {
            kept()?.let(::use)
            if (origin != null) runCatching { fetched() }.onSuccess(::use).onFailure { Log.w(TAG, "Network pointer not read: ${it.message}") }
        }
    }

    private fun use(n: Net) {
        if (net?.name == n.name) return
        net = n
        current.value = n.name
        // Tiles of a network no longer current are never read again.
        root.listFiles()?.filter { it.isDirectory && it.name != n.name }?.forEach { it.deleteRecursively() }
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
                    if (!NetNative.insert(h, t.tile, bytes)) { File(File(root, n.name), t.tile.toString()).delete(); return null }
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
        val file = File(File(root, n.name), t.tile.toString())
        if (file.length() == t.length.toLong()) runCatching { return file.readBytes() }
        return try {
            // Only a true partial response: a portal page or a server ignoring Range must not be kept as a tile.
            get(n.url, t.offset until t.offset + t.length, partial = true).takeIf { it.size == t.length }?.also { bytes ->
                runCatching { file.parentFile?.mkdirs(); replace(file, bytes) }
            }
        } catch (e: IOException) {
            null
        }
    }

    private fun kept(): Net? = runCatching {
        val (url, name) = address(File(root, POINTER).readText()) ?: return null
        Net(name, url, File(root, "$name.head").readBytes().also { if (it.size < headLength(it)) return null })
    }.getOrNull()

    private fun fetched(): Net {
        val text = get("/topo/$POINTER", null).decodeToString()
        val (url, name) = address(text) ?: throw IOException("unexpected network address")
        net?.takeIf { it.name == name }?.let { return it }
        var head = get(url, 0L until HEAD_GUESS)
        val length = headLength(head)
        head = if (length <= head.size) head.copyOf(length) else get(url, 0L until length).also { if (it.size != length) throw IOException("short network header") }
        root.mkdirs()
        replace(File(root, "$name.head"), head)
        replace(File(root, POINTER), text.encodeToByteArray())
        root.listFiles { f -> f.name.endsWith(".head") && f.name != "$name.head" }?.forEach { it.delete() }
        return Net(name, url, head)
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
        private val URL = Regex("\"url\"\\s*:\\s*\"(/topo/([A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.tnk))\"")
        /** More than a national network's header, so one request reads it all. */
        private const val HEAD_GUESS = 64L shl 10
        private const val MAX_HEAD = 4 shl 20
        private const val MAX_BLOCK = 16 shl 20
        /** Rounds of "these tiles first" one question may take; a leg across the country needs a few dozen. */
        private const val MOST_ROUNDS = 400

        /** The network's address and file name from the pointer: only a file directly under /topo/ on Bushline's own origin. */
        internal fun address(pointer: String): Pair<String, String>? = URL.find(pointer)?.let { it.groupValues[1] to it.groupValues[2] }

        /** The header's length, from a network file's first bytes. */
        internal fun headLength(head: ByteArray): Int {
            if (head.size < 12 || String(head, 0, 8, Charsets.US_ASCII) != "TOPONETW") throw IOException("not a walking network")
            return ByteBuffer.wrap(head, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int.also { if (it !in 12..MAX_HEAD) throw IOException("unreasonable network header") }
        }
    }
}
