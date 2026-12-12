package nz.bushline.app.topo

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import nz.bushline.app.Perf
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CustomLayer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.log2

/**
 * The vector Topo basemap on one map: a MapLibre custom layer whose host is the native renderer. It is in
 * the style only while Topo is the basemap, so its GPU memory goes with it.
 */
class TopoLayer(context: Context, private val packs: TopoPacks, cacheRoot: java.io.File) : TopoSink {
    private val density = context.resources.displayMetrics.density
    private var handle: Long
    private val main = Handler(Looper.getMainLooper())
    private val repaintPosted = AtomicBoolean()
    private var map: MapLibreMap? = null
    private var retried = 0L
    @Volatile private var localOnly = false
    var detail by mutableStateOf(TopoDetail.Normal)
        private set
    private var shown: List<TopoPacks.Pack> = emptyList()

    init {
        val lowRam = context.getSystemService(ActivityManager::class.java).isLowRamDevice
        handle = if (TopoNative.available) TopoNative.create(this, (if (lowRam) 96L else 160L) shl 20, (if (lowRam) 48L else 72L) shl 20, density,
            Build.VERSION.SDK_INT, java.io.File(cacheRoot, "topo-pipelines").path) else 0
        if (handle != 0L && TopoNative.logging()) logPower(context.getSystemService(BatteryManager::class.java))
    }

    /** With the renderer's timings (adb shell setprop debug.bushline.topo.log 1): the battery's current, each second. */
    private fun logPower(battery: BatteryManager) {
        main.postDelayed(object : Runnable {
            override fun run() {
                if (handle == 0L) return
                Log.i(TAG, "battery ${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)} uA")
                main.postDelayed(this, 1000)
            }
        }, 1000)
    }

    /** Whether this build can draw vector Topo at all. */
    val available get() = handle != 0L

    /**
     * The zoom from which the packs draw on this screen, or null with none: the widest view is in ground
     * metres per device pixel, so a denser screen reaches further out. Taken at Aotearoa's middle latitude.
     */
    val drawsFrom: Double?
        get() = shown.lastOrNull()?.let { widest -> log2(METRES_PER_DP_Z0 * cos(Math.toRadians(41.0)) / (maxUpp(widest) * density)) }

    fun bind(m: MapLibreMap) {
        map = m
        if (handle == 0L) return
        m.addOnCameraMoveStartedListener { if (handle != 0L) TopoNative.setMoving(handle, true) }
        // The frame after the camera stops redraws the map sharp, at its exact scale.
        m.addOnCameraIdleListener {
            if (handle == 0L) return@addOnCameraIdleListener
            TopoNative.setMoving(handle, false)
            // A tile that failed on a weak link stays blank otherwise: connectivity never "returned".
            val now = SystemClock.elapsedRealtime()
            if (!localOnly && now - retried > RETRY_MS) { retried = now; TopoNative.retry(handle) }
            m.triggerRepaint()
        }
    }

    fun setPacks(list: List<TopoPacks.Pack>) {
        if (handle == 0L || list == shown) return
        for (slot in listOf(TopoNative.MAIN, TopoNative.OVERVIEW)) {
            val pack = list.firstOrNull { it.slot == slot }
            if (pack === shown.firstOrNull { it.slot == slot }) continue
            val set = Perf.span("topo.setPack") { TopoNative.setPack(handle, slot, pack?.source ?: 0, pack?.head, pack?.let(::maxUpp) ?: 0.0) }
            if (!set && pack != null) {
                pack.rejected = true
                TopoNative.setPack(handle, slot, 0, null, 0.0)
                Log.w(TAG, "Pack ${pack.pointer.name} not accepted")
            }
        }
        shown = list
        detail = if (list.any { it.slot == TopoNative.MAIN && it.rejected }) TopoDetail.Missing else TopoDetail.Normal
        map?.triggerRepaint()
    }

    private fun maxUpp(pack: TopoPacks.Pack): Double =
        if (pack.slot == TopoNative.OVERVIEW) minOf(pack.pointer.maxUpp ?: OVERVIEW_MAX_UPP, OVERVIEW_MAX_UPP) else pack.pointer.maxUpp ?: 0.0

    /** Puts the layer in [style] or takes it out. In, it sits over the vector backdrop and under every overlay. */
    fun show(style: Style, on: Boolean) {
        val present = style.getLayer(ID) != null
        val needed = on && handle != 0L && shown.any { it.slot == TopoNative.MAIN && !it.rejected }
        if (needed == present) return
        if (!needed) { style.removeLayer(ID); return }
        val host = TopoNative.newHost(handle)
        if (host == 0L) return
        val layer = CustomLayer(ID, host)
        if (style.getLayer(BELOW) != null) style.addLayerBelow(layer, BELOW) else style.addLayer(layer)
        Perf.mark("topo.layer")
    }

    /** Asks again for tiles that could not be read, as when the network returns. */
    fun retry() { if (handle != 0L) { TopoNative.retry(handle); map?.triggerRepaint() } }

    fun stats(): TopoStats? = if (handle == 0L) null else TopoStats.of(TopoNative.stats(handle))

    fun network(online: Boolean) {
        if (handle == 0L) return
        localOnly = !online
        TopoNative.setOffline(handle, !online)
        if (online) packs.recheck() else packs.offline()
        retry()
    }

    override fun block(source: Int, level: Int, tx: Int, ty: Int, offset: Long, length: Int): ByteArray? =
        packs.block(source, level, tx, ty, offset, length, localOnly)

    override fun reject(source: Int, level: Int, tx: Int, ty: Int, bytes: ByteArray) =
        packs.reject(source, level, tx, ty, bytes)

    override fun detail(value: Int) {
        main.post { if (handle != 0L) detail = TopoDetail.entries.getOrElse(value) { TopoDetail.Missing } }
    }

    override fun repaint() {
        if (repaintPosted.compareAndSet(false, true)) main.post { repaintPosted.set(false); map?.triggerRepaint() }
    }

    /** The map is going; MapLibre frees the renderer's GPU state with its style. */
    fun close() {
        map = null
        if (handle != 0L) TopoNative.destroy(handle)
        handle = 0
    }

    companion object {
        private const val TAG = "Topo"
        /** Failed tiles are asked for again when the map next comes to rest, at most this often. */
        private const val RETRY_MS = 15_000L
        const val ID = "topo-vector"
        /** The lowest overlay layer of the style, always present. */
        private const val BELOW = "available-casing"
        /** Ground metres per density-independent pixel at zoom 0 on the equator (512 px tiles). */
        private const val METRES_PER_DP_Z0 = 78_271.516_964
        /**
         * The widest view vector Topo draws, ground metres per device pixel (Topo250 level 4). Levels 5 and 6
         * print a band of sea tint across Canterbury along a tile edge; wider views show the vector backdrop.
         */
        const val OVERVIEW_MAX_UPP = 640.0
    }
}
