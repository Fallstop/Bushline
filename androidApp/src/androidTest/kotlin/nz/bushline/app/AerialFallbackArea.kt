package nz.bushline.app

import android.app.Activity
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import nz.bushline.app.download.DownloadStore
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.tileapi.*
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import nz.bushline.shared.tileapi.Tile
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Synthetic placement: Bark Bay's opaque z18 bytes stand in for the Otago corner's z17 parent. */
internal class AerialFallbackArea(activity: Activity) : AutoCloseable {
    val child = AerialTiles.CORNER
    val parent = Tile(17, child.x / 2, child.y / 2)
    val parentBytesFrom = AerialTiles.LAND.last()
    val fake = TileApiFixture(linkedMapOf(parent to AerialTiles.bytes(parentBytesFrom), child to AerialTiles.bytes(child)),
        attribution = "Synthetic parent placement of LINZ Tasman and Otago imagery; CC BY 4.0; test only", cellZoom = 17)
    private val root = File(activity.cacheDir, "aerial-fallback-${System.nanoTime()}").apply { mkdirs() }
    private val transport = OriginHttpTransport(fake.origin, true)
    private val metadata = MetadataClient(transport, File(root, "metadata"))
    val release = metadata.refresh()
    private val store = DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0)
    private val areas = AreaStore(store, metadata)
    val served: MutableSet<Tile> = Collections.synchronizedSet(mutableSetOf())
    private val client = tileHttpClient(File(root, "cache"), fake.origin,
        InstalledTiles { r, l, t -> areas.resolve(r, l, t)?.also { if (it.bytes != null) served += t } }, { false })
    private val graph = ImageryProbe.graph(activity)
    private val connected = MapLibre.isConnected()
    val requestsAfterInstall: Int

    init {
        val plan = AreaPlanner.plan(release.indices, AreaPlanner.bounds(Bounds(168.0, -48.0, 174.0, -40.0)), 17..18)
        check(plan.objects.size == 1)
        areas.install("fallback-test", "r1", plan, release)
        requestsAfterInstall = fake.requests.size
    }

    fun attach(map: MapLibreMap) {
        val bundled = InstrumentationRegistry.getInstrumentation().targetContext.assets.open("style/alidade.json")
            .bufferedReader().use { it.readText() }
        val layers = Json.parseToJsonElement(bundled).jsonObject.getValue("layers").jsonArray.filter {
            it.jsonObject["id"]?.jsonPrimitive?.content in setOf("imagery-fallback-raster", "imagery-raster")
        }
        check(layers.size == 2)
        val base = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#ff00ff"}},${layers.joinToString(",")}]}"""
        val wired = LayerSources.wireStyle(base, release, fake.origin)
        val loaded = CountDownLatch(1)
        MapLibre.setConnected(true)
        HttpRequestUtil.setOkHttpClient(client)
        ImageryProbe.onMain {
            map.setMaxZoomPreference(20.0)
            map.setStyle(Style.Builder().fromJson(wired)) { loaded.countDown() }
        }
        check(loaded.await(20, TimeUnit.SECONDS)) { "fallback fixture style did not load" }
    }

    override fun close() {
        graph.tiles.startHttpForTest()
        MapLibre.setConnected(connected)
        client.dispatcher.cancelAll()
        client.cache!!.close()
        areas.close(); store.close(); fake.close()
        root.deleteRecursively()
    }
}
