package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in measurement of the app's own map on the live release: the camera visits the same 32 views on one
 * basemap, each until MapLibre is idle, then process memory is read. Camera moves rather than gestures keep
 * runs comparable. Run one variant per process:
 *
 *     am instrument -w -e class nz.bushline.app.MapMemoryProbe -e mapMemory Topo|Aerial
 *         [-e prefetchDelta N] [-e tileCache false] nz.bushline.app.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class MapMemoryProbe {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val args = InstrumentationRegistry.getArguments()

    private fun memory(): Map<String, Int> {
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        return listOf("summary.total-pss", "summary.native-heap", "summary.graphics", "summary.java-heap")
            .associate { it.removePrefix("summary.") to (mi.getMemoryStat(it)?.toIntOrNull() ?: -1) }
    }

    @Test fun visitTheSameViews() {
        val basemap = args.getString("mapMemory")
        assumeTrue("opt-in: -e mapMemory Topo|Aerial", basemap != null)
        val map = ImageryProbe.settledMap(rule, rule.activity)
        val graph = ImageryProbe.graph(rule.activity)
        val drawable = if (basemap == "Aerial") graph.tiles.release.value?.indices?.any { it.layer.id == "aerial" } == true
            else graph.topo.packs.value.isNotEmpty()
        assumeTrue("no $basemap data on this phone, so the views would measure nothing", drawable)
        rule.onNodeWithContentDescription("Map layers").performClick()
        rule.onNodeWithText(basemap!!).performClick()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        val delta = args.getString("prefetchDelta")?.toInt()
        val cache = args.getString("tileCache")?.toBoolean()
        ImageryProbe.onMain {
            delta?.let { map.prefetchZoomDelta = it }
            cache?.let { map.setTileCacheEnabled(it) }
        }
        // Tongariro: Topo, aerial photos and DOC tracks all cover it.
        val views = (0 until 4).flatMap { i -> (0 until 4).flatMap { j ->
            listOf(13.0, 15.0).map { z -> Triple(-39.10 - i * 0.03, 175.55 + j * 0.04, z) }
        } }
        val times = views.map { (lat, lon, z) -> ImageryProbe.move(rule.activity, map, lat, lon, z) }.sorted()
        val after = memory()
        Log.i(AvifRenderProofTest.TAG, "map memory $basemap prefetchDelta=${delta ?: "default"} tileCache=${cache ?: "default"}: " +
            "${views.size} views, idle median ${times[times.size / 2]} ms; KiB $after")
    }
}
