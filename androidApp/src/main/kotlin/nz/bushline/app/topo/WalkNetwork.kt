package nz.bushline.app.topo

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import okhttp3.OkHttpClient
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Whole-file readiness is independent of the map area download. During an update the old file is still usable. */
data class WalkCoverage(
    val checking: Boolean = true, val stored: Long = 0, val total: Long = 0, val received: Long? = null,
    val failed: Boolean = false, val available: Boolean = false, val waiting: Boolean = false,
) {
    val ready get() = stored > 0
    val downloading get() = received != null
}

/**
 * The walking network: every road and track as one graph a leg can be routed over, in a single immutable
 * file on Bushline's server (toporender/NETWORK.md). Like the Topo packs it is read a tile at a time by
 * range request, and tiles once read are kept for good. The whole country is about 18 MB, so a phone that
 * keeps an offline area, or is on a network that is not metered, fetches all of it once ([keepAll]): a leg
 * must still route in the hills.
 */
class WalkNetwork(
    private val root: File, private val origin: String?, private val http: () -> OkHttpClient, private val scope: CoroutineScope,
    private val wholeHttp: () -> OkHttpClient = http,
    private val canContinue: () -> Boolean = { true },
    private val connected: () -> Boolean = { true },
    /** Whether fetching the whole file unasked would cost the user nothing. */
    private val unmetered: () -> Boolean = { false },
) {
    /** What the pointer says: where the file is, and its size and SHA-256 when it gives them. */
    internal data class Address(val url: String, val name: String, val bytes: Long, val sha256: String?)

    private val files = WalkFiles(root, origin, http)
    private val current = MutableStateFlow<String?>(null)
    val name = current.asStateFlow()
    private val generation = MutableStateFlow(0L)
    /** Clear provisional legs when a whole pack replaces the same header or failed tiles become reachable. */
    val revision = generation.asStateFlow()
    private val progress = MutableStateFlow(WalkCoverage())
    val coverage = progress.asStateFlow()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val check = AtomicBoolean(true)
    @Volatile private var wanted = false
    @Volatile private var net: WalkPack? = null
    private var handle = 0L
    private var opened: WalkPack? = null
    private var whole: RandomAccessFile? = null
    /** Do not wait twice for an unreachable block on the same leg. */
    @Volatile private var downUntil = 0L

    /** One worker serialises refresh and full downloads. Routing never waits for a download. */
    fun start() {
        requests.trySend(Unit)
        scope.launch(Dispatchers.IO) {
            runCatching { files.stored() }.onSuccess { it?.let(::use) }
                .onFailure { Log.w(TAG, "Cannot open stored network", it) }
            progress.value = status().copy(checking = net == null && origin != null && connected())
            if (origin == null) return@launch
            for (request in requests) {
                if (!connected()) {
                    // Preserve the pending check even when we have a usable
                    // copy. Going online should find updates without a restart.
                    check.set(true)
                    progress.value = status()
                    continue
                }
                val refresh = check.getAndSet(false)
                val before = net
                val retry = progress.value.failed || (progress.value.waiting && before?.whole != null)
                if (!refresh && before?.whole != null && !retry) continue
                try {
                    if (retry) progress.value = status().copy(checking = true)
                    val n = if (refresh || before == null || retry) files.latest(before) else before
                    retryUnavailable()
                    // Publish a new header now only if the old file was not ready offline.
                    if (n !== before && before?.whole == null) publish(n)
                    if (n.whole == null && n.downloadable && (wanted || runCatching(unmetered).getOrDefault(false))) {
                        val client = wholeHttp()
                        progress.value = status().copy(total = n.at.bytes, received = 0L)
                        publish(files.download(n, client) {
                            // A preference change can also stop a whole-country transfer already under way.
                            if (!canContinue()) throw nz.bushline.app.download.WaitingForUnmetered()
                            progress.value = progress.value.copy(received = it)
                        })
                    }
                    progress.value = status()
                } catch (_: nz.bushline.app.download.WaitingForUnmetered) {
                    progress.value = status().copy(waiting = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    // Keep the current version active, including across a process restart.
                    progress.value = status().copy(failed = true)
                    Log.w(TAG, "Could not update walking network", e)
                }
            }
        }
    }

    private fun status(): WalkCoverage {
        val n = net
        return WalkCoverage(checking = false, stored = n?.whole?.let { n.at.bytes } ?: 0,
            total = n?.takeIf { it.downloadable }?.at?.bytes ?: 0, available = n != null)
    }

    fun refresh() {
        check.set(true)
        requests.trySend(Unit)
    }

    private fun retryUnavailable() {
        if (downUntil == 0L) return
        downUntil = 0L
        generation.update { it + 1 }
    }

    /** Returning connectivity should immediately revisit a missing tile. Wi-Fi never grants
     * permission for a future automatic whole-file update on metered data. */
    fun reconnected() {
        retryUnavailable()
        if (!progress.value.downloading && (check.get() || progress.value.failed || progress.value.waiting ||
                (net?.whole == null && (wanted || runCatching(unmetered).getOrDefault(false))))) {
            requests.trySend(Unit)
        }
    }

    /** Called when an area is kept or the user requests the network or a retry. */
    fun keepAll() {
        wanted = true
        if (!progress.value.downloading) requests.trySend(Unit)
    }

    private fun publish(n: WalkPack) {
        files.commit(n)
        use(n)
    }

    @Synchronized private fun use(n: WalkPack) {
        if (net === n) return
        whole?.close()
        whole = null
        net = n
        current.value = n.name
        generation.update { it + 1 }
        files.prune(n)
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
                    if (!NetNative.insert(h, t.tile, bytes)) { files.blockFile(n, t.tile).delete(); return null }
                }
                else -> return answer
            }
        }
        return null
    }

    private fun handleFor(n: WalkPack): Long {
        if (opened !== n) {
            if (handle != 0L) NetNative.close(handle)
            // A build whose library predates the router has no such function.
            handle = try { NetNative.open(n.head) } catch (e: UnsatisfiedLinkError) { 0L }
            opened = n
        }
        return handle
    }

    private fun block(n: WalkPack, t: NetWire.Block): ByteArray? {
        if (t.length !in 1..MAX_BLOCK || t.offset < 0 || t.offset > Long.MAX_VALUE - t.length) return null
        if (n.at.bytes > 0 && t.offset > n.at.bytes - t.length) return null
        if (n.whole != null) {
            return runCatching {
                val reader = whole ?: RandomAccessFile(n.whole, "r").also { whole = it }
                reader.seek(t.offset)
                ByteArray(t.length).also(reader::readFully)
            }.getOrNull()
        }
        if (System.nanoTime() < downUntil && !files.blockFile(n, t.tile).isFile) return null
        return try {
            files.readBlock(n, t, connected())
        } catch (_: IOException) {
            downUntil = System.nanoTime() + RETRY_NANOS
            null
        }
    }

    companion object {
        private const val TAG = "WalkNetwork"
        private val URL = Regex("\"url\"\\s*:\\s*\"(/topo/([A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.tnk))\"")
        private val BYTES = Regex("\"bytes\"\\s*:\\s*(\\d{1,12})")
        private val SHA256 = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"")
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
