package nz.bushline.app.map

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.log.Logger
import org.maplibre.android.log.LoggerDefinition

/**
 * Notices that the map has lost its GPU device, as happens when the driver gives up on a frame. MapLibre keeps the
 * dead device for as long as its view lives and draws black, and says so only in its log. Each new [generation] asks
 * for a new map view.
 */
class MapDevice(private val now: () -> Long) {
    private val generations = MutableStateFlow(0)
    private var rebuilt: Long? = null
    val generation: StateFlow<Int> = generations.asStateFlow()

    /** An error MapLibre logged, on any thread. The old view repeats its own every frame until it has gone. */
    @Synchronized
    fun heard(tag: String?, message: String?) {
        if (tag != RENDERER || message?.contains("ErrorDeviceLost") != true) return
        val at = now()
        if (rebuilt?.let { at - it < AGAIN_MS } == true) return
        rebuilt = at
        generations.value++
    }

    /** Listens to MapLibre's log, which still goes to Android's. */
    fun listen() = Logger.setLoggerDefinition(object : LoggerDefinition {
        override fun v(tag: String?, msg: String?) { Log.v(tag, "$msg") }
        override fun v(tag: String?, msg: String?, tr: Throwable?) { Log.v(tag, msg, tr) }
        override fun d(tag: String?, msg: String?) { Log.d(tag, "$msg") }
        override fun d(tag: String?, msg: String?, tr: Throwable?) { Log.d(tag, msg, tr) }
        override fun i(tag: String?, msg: String?) { Log.i(tag, "$msg") }
        override fun i(tag: String?, msg: String?, tr: Throwable?) { Log.i(tag, msg, tr) }
        override fun w(tag: String?, msg: String?) { Log.w(tag, "$msg") }
        override fun w(tag: String?, msg: String?, tr: Throwable?) { Log.w(tag, msg, tr) }
        override fun e(tag: String?, msg: String?) { Log.e(tag, "$msg"); heard(tag, msg) }
        override fun e(tag: String?, msg: String?, tr: Throwable?) { Log.e(tag, msg, tr); heard(tag, msg) }
    })

    private companion object {
        const val RENDERER = "Mbgl-MapRenderer"
        const val AGAIN_MS = 5_000L
    }
}
