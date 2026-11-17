package nz.bushline.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.tileapi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.maps.Style
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class TileHttpHookTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun disconnectedNativeRequestsRequireReachabilityOverride() {
        val attempts = AtomicInteger()
        val png = android.util.Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1kAAAAASUVORK5CYII=", 0)
        val http = tileHttpClient(File(rule.activity.cacheDir, "hook-proof"), "https://bushline.invalid",
            InstalledTiles { _, _, _ -> attempts.incrementAndGet(); InstalledTile(png, "png", "none") }, { false })
        // Only after the app's own style has loaded, or its release tiles would come through this client.
        val map = ImageryProbe.settledMap(rule, rule.activity)
        HttpRequestUtil.setOkHttpClient(http)
        val style = """{"version":8,"sources":{"test":{"type":"raster","tiles":["https://bushline.invalid/v1/r/proof/t/aerial/{z}/{x}/{y}"],"tileSize":256,"minzoom":0,"maxzoom":0}},"layers":[{"id":"test","type":"raster","source":"test"}]}"""
        try {
            MapLibre.setConnected(false)
            ImageryProbe.onMain { map.setStyle(Style.Builder().fromJson(style)) }
            android.os.SystemClock.sleep(2000)
            assertEquals("native dispatcher bypassed disconnected guard", 0, attempts.get())
            MapLibre.setConnected(true)
            rule.waitUntil(15_000) { attempts.get() > 0 }
            assertTrue(attempts.get() > 0)
        } finally {
            MapLibre.setConnected(null)
            (rule.activity.application as BushlineApplication).graph.tiles.startHttpForTest()
            http.cache!!.close()
        }
    }
}
