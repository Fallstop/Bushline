package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pans over every published aerial test tile at z18 and z19, from an installed area, twice, reading process
 * memory after each pass. A measurement bounded only loosely, so that a runaway cache fails; emulator GPU
 * memory may live on the host and not appear.
 */
@RunWith(AndroidJUnit4::class)
class ImageryMemoryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun memory(label: String): Map<String, Int> {
        Runtime.getRuntime().gc()
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val keys = listOf("summary.total-pss", "summary.native-heap", "summary.graphics", "summary.java-heap")
        return keys.associateWith { mi.getMemoryStat(it)?.toIntOrNull() ?: -1 }.also { Log.i(AvifRenderProofTest.TAG, "memory $label KiB $it") }
    }

    private fun pass(label: String, map: org.maplibre.android.maps.MapLibreMap): List<Long> {
        val times = AerialTiles.ALL.flatMap { t ->
            listOf(128.0, 384.0).flatMap { p -> listOf(18.0, 19.0).map { z ->
                val (lat, lon) = AerialTiles.latLon(t, p, p)
                ImageryProbe.move(rule.activity, map, lat, lon, z)
            } }
        }.sorted()
        Log.i(AvifRenderProofTest.TAG, "pan $label: ${times.size} views to idle, median ${times[times.size / 2]} ms, max ${times.last()} ms")
        return times
    }

    @Test fun panningAerialStaysBounded() {
        val map = ImageryProbe.settledMap(rule, rule.activity)
        val start = memory("start (app map)")
        AerialArea(rule.activity).use { area ->
            area.attach(map)
            pass("first", map)
            val first = memory("after first aerial pass")
            pass("second", map)
            val again = memory("after second aerial pass")
            ImageryProbe.onMain { RenderProbe.find(rule.activity.window.decorView)!!.onLowMemory() }
            Thread.sleep(1000)
            memory("after onLowMemory")
            val growth = first.getValue("summary.total-pss") - start.getValue("summary.total-pss")
            val repeat = again.getValue("summary.total-pss") - first.getValue("summary.total-pss")
            Log.i(AvifRenderProofTest.TAG, "aerial PSS growth $growth KiB over the app map; second pass $repeat KiB")
            assertTrue("PSS grew $repeat KiB on a second pass over the same tiles", repeat < 64 * 1024)
            assertTrue("aerial PSS growth $growth KiB", growth < 256 * 1024)
            assertTrue("no tile came from the installed area", area.served.get() > 0)
        }
    }
}
