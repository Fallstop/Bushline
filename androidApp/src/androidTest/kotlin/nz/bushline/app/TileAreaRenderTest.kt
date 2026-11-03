package nz.bushline.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.download.*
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

@RunWith(AndroidJUnit4::class)
class TileAreaRenderTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    /** A real LINZ Topo50 AVIF tile from androidTest assets, served as a one-cell release. */
    @Test fun coldStoreRendersInstalledAvifCellWithoutNetworkThenFetchesLive() {
        val t = Topo50Tiles.TILES.first()
        val tile = t.tile; val z = tile.z; val x = tile.x; val y = tile.y
        val avif = t.avif()
        val decoded = Topo50Tiles.pixels(Topo50Tiles.imageDecoder(avif).bitmap)
        // Texels 200..224 square: compared as means, like Topo50AvifTest's blocks, so a contour line can't decide it.
        val (x0, x1) = 200 to 224
        val colour = Topo50Tiles.mean(decoded, 512, x0, x0, x1, x1)
        val (lat, lon) = t.latLon(212.0, 212.0)
        TileApiFixture(tile, avif).use { fake ->
            val root = File(rule.activity.cacheDir, "area-proof-${System.nanoTime()}").apply { mkdirs() }
            val transport = OriginHttpTransport(fake.origin, true)
            val metadata = MetadataClient(transport, File(root, "metadata"))
            val release = metadata.refresh()
            val polygon = AreaPlanner.bounds(Bounds(lon - 0.00001, lat - 0.00001, lon + 0.00001, lat + 0.00001))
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
            fun style(revision: String, origin: String = fake.origin) = """{"version":8,"sources":{"aerial":{"type":"raster","tiles":["${origin}/v1/r/$revision/t/aerial/{z}/{x}/{y}"],"tileSize":512,"minzoom":$z,"maxzoom":$z}},"layers":[{"id":"background","type":"background","paint":{"background-color":"#ff00ff"}},{"id":"photo","type":"raster","source":"aerial","paint":{"raster-fade-duration":0}}]}"""
            try {
                MapLibre.setConnected(true)
                HttpRequestUtil.setOkHttpClient(offline)
                ImageryProbe.onMain { map.setMaxZoomPreference(20.0); map.setStyle(Style.Builder().fromJson(style("device-r1"))) }
                ImageryProbe.move(rule.activity, map, lat, lon, z.toDouble())
                val corner = { texel: Int -> t.latLon(texel.toDouble(), texel.toDouble()).let { (a, o) -> ImageryProbe.screen(map, a, o) } }
                val (sx0, sy0) = corner(x0); val (sx1, sy1) = corner(x1)
                val drawn = ImageryProbe.untilRendered(map, sample = { b -> Topo50Tiles.mean(Topo50Tiles.pixels(b), b.width, sx0, sy0, sx1, sy1) }) {
                    Topo50Tiles.maxDiff(it, colour) <= 8
                }
                assertTrue("drew $drawn, decoded $colour", Topo50Tiles.maxDiff(drawn, colour) <= 8)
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
