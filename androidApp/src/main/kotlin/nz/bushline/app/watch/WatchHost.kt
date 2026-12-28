package nz.bushline.app.watch

import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.Perf
import nz.bushline.app.topo.LocalTopo
import nz.bushline.app.topo.WatchNative
import java.io.File
import java.util.concurrent.Executors

/** What outlives a visit of the watch app: the files it is answered from, and whether the Pebble app lets us speak to it. */
class WatchHost(
    root: File, val base: WatchBase, topo: LocalTopo, private val scope: CoroutineScope,
    /** Opens the watch app on every watch, and says what became of that. */
    private val openApp: suspend () -> Sent,
) {
    /** Reads and draws tiles one after another, at the priority of the threads that prepare the map's own. */
    internal val worker = Executors.newSingleThreadExecutor { work ->
        Thread { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }.apply { name = "watch-tiles"; isDaemon = true }
    }.asCoroutineDispatcher()
    val tiles: WatchTiles = BaseTiles(base.held).let { wide ->
        PhoneTiles(wide, DrawnTiles(topo, WatchNative, wide::names, scope, worker, SystemClock::elapsedRealtime) {
            if (Perf.logging) Log.d(WatchLinkService.TAG, it)
        })
    }
    val parts = LineParts(File(root, "line"))
    val show = WatchShow(scope) {
        val sent = openApp()
        if (sent == Sent.REFUSED) withContext(Dispatchers.IO) { allowed(false) }
        sent == Sent.TAKEN
    }
    private val marker = File(root, "refused")
    private var told = false
    private val state = MutableStateFlow(false)
    /** The Pebble app refused the last message. It can only be asked while the watch app is open, so its answer is kept. */
    val refused = state.asStateFlow()
    /** Whether there is a watch to show something on: its app has spoken to this phone, and may be spoken to. */
    val there = base.spoken.combine(refused) { spoken, refused -> spoken && !refused }

    fun start() {
        base.start()
        scope.launch(Dispatchers.IO) { recall() }
    }

    @Synchronized internal fun recall() {
        if (!told) state.value = marker.isFile
    }

    /** What the Pebble app did with a message, either way. Not for the main thread: a change is written to the disk. */
    @Synchronized fun allowed(yes: Boolean) {
        if (yes) base.met()
        if (told && state.value == !yes) return
        told = true
        state.value = !yes
        runCatching { if (yes) marker.delete() else { marker.parentFile?.mkdirs(); marker.createNewFile() } }
    }
}
