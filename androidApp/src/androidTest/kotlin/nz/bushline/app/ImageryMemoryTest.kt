package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.imagery.ImageryState
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * Pans one 5×5 grid of views over the imagery at z16.5 (Topo50's limit; z18 imagery tiles) on Topo50 and then on Aerial,
 * timing each view until MapLibre is idle and reading process memory. A measurement, bounded only
 * loosely so that a runaway cache fails; emulator GPU memory may live on the host and not appear.
 */
@RunWith(AndroidJUnit4::class)
class ImageryMemoryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    private fun memory(label: String): Map<String, Int> {
        Runtime.getRuntime().gc()
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val keys = listOf("summary.total-pss", "summary.native-heap", "summary.graphics", "summary.java-heap")
        return keys.associateWith { mi.getMemoryStat(it)?.toIntOrNull() ?: -1 }.also { Log.i(AvifRenderProofTest.TAG, "memory $label KiB $it") }
    }

    private fun pan(label: String): List<Long> {
        val map = ImageryProbe.map(rule.activity)
        val times = mutableListOf<Long>()
        for (i in 0 until 5) for (j in 0 until 5) {
            times += ImageryProbe.move(rule.activity, map, -40.966 + i * 0.0047, 173.042 + j * 0.0065, 16.5)
        }
        val s = times.sorted()
        Log.i(AvifRenderProofTest.TAG, "pan $label: ${s.size} views to idle, median ${s[s.size / 2]} ms, p95 ${s[s.size * 95 / 100]} ms, max ${s.last()} ms")
        return times
    }

    private fun choose(name: String) {
        rule.onNodeWithContentDescription("Map layers").performClick()
        rule.onNodeWithText(name).performClick()
        rule.onNodeWithContentDescription("Close Map layers").performClick()
        rule.waitForIdle()
    }

    @Test fun panningAerialStaysBounded() {
        assumeTrue("build has no imagery", ImageryProbe.bundledManifest() != null)
        assumeTrue(ImageryProbe.awaitReady(rule.activity) is ImageryState.Ready)
        rule.waitUntil(30_000) { RenderProbe.find(rule.activity.window.decorView) != null }
        Thread.sleep(1500)
        val start = memory("start (Topo50)")
        pan("Topo50")
        val topo = memory("after Topo50 pan")
        choose("Aerial")
        pan("Aerial first pass")
        val aerial = memory("after Aerial pan")
        pan("Aerial second pass")
        val again = memory("after second Aerial pan")
        choose("Topo50")
        ImageryProbe.onMain { RenderProbe.find(rule.activity.window.decorView)!!.onLowMemory() }
        Thread.sleep(1000)
        memory("after back to Topo50 + onLowMemory")
        val growth = again.getValue("summary.total-pss") - topo.getValue("summary.total-pss")
        Log.i(AvifRenderProofTest.TAG, "aerial PSS growth over Topo50 ${growth} KiB (start ${start["summary.total-pss"]}, aerial ${aerial["summary.total-pss"]})")
        assertTrue("PSS grew ${growth} KiB on a second pass over the same tiles", again.getValue("summary.total-pss") - aerial.getValue("summary.total-pss") < 64 * 1024)
        assertTrue("aerial PSS growth $growth KiB", growth < 256 * 1024)
    }
}
