package nz.bushline.app.watch

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nz.bushline.app.download.WaitingForUnmetered
import okhttp3.OkHttpClient
import java.io.File

/**
 * The base of the watch's map: the whole country at 32 m to the pixel and wider, and the names for the closer levels,
 * in one immutable file of some 24 MB on Bushline's server (pebble/docs/formats.md). It is kept whole, so that a watch
 * is answered with no signal, and only on phones that a Bushline watch app has spoken to.
 */
class WatchBase(
    root: File, private val origin: String?, http: () -> OkHttpClient, private val scope: CoroutineScope,
    private val wholeHttp: () -> OkHttpClient = http,
    /** Whether a download that has begun may go on. */
    private val canContinue: () -> Boolean = { true },
    private val connected: () -> Boolean = { true },
    /** Whether fetching the file unasked would cost the user nothing. */
    private val unmetered: () -> Boolean = { false },
) {
    /** The pack this phone has, if any. */
    class Held(val pack: GridPack?)

    private val files = WatchFiles(root, origin, http)
    private val marker = File(root, "met")
    private val state = MutableStateFlow<Held?>(null)
    /** Null until this phone has looked at what it has. */
    val held = state.asStateFlow()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val heard = MutableStateFlow(false)
    /** Whether a Bushline watch app has ever spoken to this phone, once that is known. */
    val spoken = heard.asStateFlow()
    /** Someone who keeps maps for where there is no signal wants the watch's there too, on any network. */
    @Volatile private var wanted = false
    /** The server is still to be asked what the newest file is, or [newest] says. */
    @Volatile private var due = true
    @Volatile private var newest: WatchFiles.Address? = null

    /** One worker opens what is kept, then fetches. Questions of the watch never wait for a download. */
    fun start() {
        scope.launch(Dispatchers.IO) {
            val kept = runCatching { if (marker.isFile) hear(); files.stored() }
                .onFailure { Log.w(TAG, "Cannot open the watch's map", it) }.getOrNull()
            state.value = Held(kept)
            // A process that ended while it changed them has left the last one.
            kept?.let { files.prune(it.name) }
            for (request in requests) {
                if (origin == null || !heard.value || !connected()) continue
                try {
                    update()
                } catch (_: WaitingForUnmetered) {
                    // Joining such a network asks again.
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    due = true
                    Log.w(TAG, "Could not update the watch's map", e)
                }
            }
        }
    }

    private fun update() {
        if (due) {
            // Before it is asked, or a [refresh] in the meantime would be forgotten.
            due = false
            newest = files.latest()
        }
        val next = newest?.takeIf { it.name != name } ?: return
        if (!allowed()) return
        val pack = files.download(next, wholeHttp()) { if (!canContinue()) throw WaitingForUnmetered() }
        files.prune(pack.name)
        val old = state.value?.pack
        state.value = Held(pack)
        old?.close()
    }

    private val name get() = state.value?.pack?.name
    private fun allowed() = wanted || runCatching(unmetered).getOrDefault(false)

    /** A Bushline watch app has spoken: from now on this phone keeps the file. Not for the main thread. */
    fun met() {
        if (hear()) runCatching { marker.parentFile?.mkdirs(); marker.createNewFile() }
    }

    /** Asks for the file once, whether the marker or the watch says so first. */
    private fun hear() = heard.compareAndSet(false, true).also { if (it) requests.trySend(Unit) }

    /** Called when an area is kept. */
    fun keepAll() {
        wanted = true
        tryAgain()
    }

    /** The server may have a newer file. */
    fun refresh() {
        due = true
        requests.trySend(Unit)
    }

    /** For when there is a network again, or another kind of network, or the watch app opens: goes on with what did not work before. */
    fun tryAgain() {
        if (due || (newest?.name ?: name) != name && allowed()) requests.trySend(Unit)
    }

    private companion object { const val TAG = "WatchBase" }
}
