package nz.bushline.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.download.*
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.imagery.PmTilesIndex
import nz.bushline.app.tileapi.*
import nz.bushline.shared.tileapi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class TileAreaRenderTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun coldStoreRendersInstalledAvifCellWithoutNetworkThenFetchesLive() {
        val ready = ImageryProbe.awaitReady(rule.activity) as ImageryState.Ready
        val check = ready.pack.manifest.colourChecks.first()
        val z = 18; val n = (1 shl z).toDouble()
        val x = floor((check.lon + 180) / 360 * n).toInt()
        val lat = check.lat * PI / 180
        val y = floor((1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * n).toInt()
        val tile = Tile(z, x, y)
        val avif = PmTilesIndex.open(ready.pack.file).tile(z, x.toLong(), y.toLong())!!
        TileApiFixture(tile, avif).use { fake ->
            val root = File(rule.activity.cacheDir, "area-proof-${System.nanoTime()}").apply { mkdirs() }
            val transport = OriginHttpTransport(fake.origin, true)
            val metadata = MetadataClient(transport, File(root, "metadata"))
            val release = metadata.refresh()
            val polygon = AreaPlanner.bounds(Bounds(check.lon - 0.00001, check.lat - 0.00001, check.lon + 0.00001, check.lat + 0.00001))
            val plan = AreaPlanner.plan(release.indices, polygon, z..z)
            DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0).use { s -> AreaStore(s, metadata).use { it.install("test", "r1", plan, release) } }
            val store = DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0)
            val areas = AreaStore(store, metadata)
            assertNotNull(metadata.lastVerified())
            val before = fake.requests.size
            val served = AtomicInteger(); val network = AtomicInteger()
            val offline = tileHttpClient(File(root, "cache-offline"), fake.origin,
                InstalledTiles { r, l, t -> served.incrementAndGet(); areas.resolve(r, l, t) }, { network.incrementAndGet(); false })
            rule.waitUntil(30_000) { RenderProbe.find(rule.activity.window.decorView) != null }
            val map = ImageryProbe.map(rule.activity)
            fun style(revision: String, origin: String = fake.origin) = """{"version":8,"sources":{"aerial":{"type":"raster","tiles":["${origin}/v1/r/$revision/t/aerial/{z}/{x}/{y}"],"tileSize":512,"minzoom":18,"maxzoom":18}},"layers":[{"id":"background","type":"background","paint":{"background-color":"#ff00ff"}},{"id":"photo","type":"raster","source":"aerial","paint":{"raster-fade-duration":0}}]}"""
            try {
                MapLibre.setConnected(true)
                HttpRequestUtil.setOkHttpClient(offline)
                ImageryProbe.onMain { map.setMaxZoomPreference(20.0); map.setStyle(Style.Builder().fromJson(style("device-r1"))) }
                ImageryProbe.move(rule.activity, map, check.lat, check.lon, 18.0)
                val (px, py) = ImageryProbe.screen(map, check.lat, check.lon)
                val rgb = ImageryProbe.untilRendered(map, sample = { ImageryProbe.rgb(it, px, py) }) { ImageryProbe.maxDiff(it, check.rgb) <= 16 }
                assertTrue(ImageryProbe.maxDiff(rgb, check.rgb) <= 16)
                assertTrue(served.get() > 0); assertEquals(0, network.get()); assertEquals(before, fake.requests.size)
                TileApiFixture(tile, avif).use { liveServer ->
                    val live = tileHttpClient(File(root, "cache-live"), liveServer.origin, InstalledTiles { _, _, _ -> null }, { true })
                    try {
                        HttpRequestUtil.setOkHttpClient(live)
                        val url = "${liveServer.origin}/v1/r/device-r1/t/aerial/$z/$x/$y"
                        live.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { response ->
                            assertEquals(200, response.code)
                            assertArrayEquals(avif, response.body!!.bytes())
                        }
                        assertTrue(liveServer.requests.any { it.contains("/t/aerial/") })
                    } finally { live.cache!!.close() }
                }
            } finally {
                ImageryProbe.graph(rule.activity).tiles.startHttpForTest()
                MapLibre.setConnected(null); offline.cache!!.close(); areas.close(); store.close()
            }
        }
    }
}
