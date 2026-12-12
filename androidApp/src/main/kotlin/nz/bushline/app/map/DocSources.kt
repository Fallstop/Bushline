package nz.bushline.app.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import nz.bushline.app.Perf
import nz.bushline.app.doc.DocSnapshot
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.CustomVectorSource
import org.maplibre.android.style.sources.CustomVectorTileProvider
import org.maplibre.android.style.sources.TileData

/** The renderer requests only the overlays that are visible. Tiles never enter the network stack. */
private class DocProvider(private val id: String, doc: DocSnapshot?) : CustomVectorTileProvider {
    private val grid by lazy { doc?.let { Perf.span("doc.index.$id") { DocTileGrid(id, it) } } }

    override suspend fun fetchTile(z: Int, x: Int, y: Int): TileData {
        try {
            return withContext(Dispatchers.Default) {
                val index = grid
                ensureActive()
                TileData.Mvt(index?.tile(z, x, y) ?: byteArrayOf())
            }
        } finally {
            // Even a fetch error calls into the native source. Never deliver
            // either result if the map retired this snapshot in the meantime.
            currentCoroutineContext().ensureActive()
        }
    }
}

internal class DocSources(private val parent: CoroutineScope) {
    private var deliveries: CoroutineScope? = null
    private var style: Style? = null
    private var revision: String? = null

    // CustomVectorSource calls nativeSetTileData / nativeSetTileError directly
    // on the provider's caller. Serialize those calls with source removal and
    // style destruction on Main. A check on a worker leaves a check/use race.
    fun clear() {
        deliveries?.cancel()
        deliveries = null
        style = null
        revision = null
    }

    fun apply(s: Style, doc: DocSnapshot?) {
        if (s === style && doc?.revision == revision) return
        if (s !== style && doc == null) return
        clear()
        val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]) + Dispatchers.Main.immediate)
        deliveries = scope
        // A provider owns one immutable snapshot. The native renderer clears
        // this source's pyramid on replacement, including off-screen tiles
        // and outstanding requests, without rebuilding any basemap layers.
        val ids = listOf(DocMapFiles.TRACKS, DocMapFiles.HUTS, DocMapFiles.CAMPSITES)
        // Keep style order, expressions, zoom ranges, visibility and selection filters intact.
        val layers = s.layers.withIndex().mapNotNull { (i, layer) ->
            val name = layer.id
            val id = when {
                name.startsWith("doc-track") -> DocMapFiles.TRACKS
                name.startsWith("doc-hut") -> DocMapFiles.HUTS
                name.startsWith("doc-campsite") -> DocMapFiles.CAMPSITES
                else -> return@mapNotNull null
            }
            Triple(i, id, layer)
        }
        for ((_, _, layer) in layers) check(s.removeLayer(layer)) { "Couldn't detach ${layer.id}" }
        for (id in ids) {
            val min = when (id) { DocMapFiles.HUTS -> 9; DocMapFiles.CAMPSITES -> 10; else -> 8 }
            check(s.removeSource(id)) { "Couldn't replace $id" }
            s.addSource(CustomVectorSource(id, DocProvider(id, doc), scope, min, 14))
        }
        for ((i, id, layer) in layers) {
            when (layer) {
                is LineLayer -> layer.setSourceLayer(id)
                is CircleLayer -> layer.setSourceLayer(id)
                is SymbolLayer -> layer.setSourceLayer(id)
                else -> error("Unsupported DOC layer ${layer.id}")
            }
            s.addLayerAt(layer, i)
        }
        revision = doc?.revision
        style = s
        Perf.mark("doc.onMap")
    }
}
