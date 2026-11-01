package nz.bushline.app

import android.app.Application
import org.maplibre.android.MapLibre

class BushlineApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // Must precede any MapView; no API key or tile server: every map source is a local file.
        MapLibre.getInstance(this)
        graph = AppGraph(this).also { it.start() }
    }
}
