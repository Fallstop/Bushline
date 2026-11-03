package nz.bushline.app

import android.app.Application
import android.os.StrictMode
import org.maplibre.android.MapLibre

class BushlineApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        if (BuildConfig.DEBUG) enableStrictMode()
        super.onCreate()
        // Must precede any MapView; no API key or tile server: every map source is a local file.
        MapLibre.getInstance(this)
        graph = AppGraph(this).also { it.start() }
    }

    /** Debug builds log disk, network and leak violations under the StrictMode tag; docs/performance.md lists them. */
    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build())
    }
}
