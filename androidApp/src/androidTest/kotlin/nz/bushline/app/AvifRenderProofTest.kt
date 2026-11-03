package nz.bushline.app

import android.os.Build
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.imagery.ImageryState
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * Proof on a real device renderer: MapLibre Native 13.7.1, told it has no network, draws the bundled
 * AVIF PMTiles through the Layers UI. Colours are compared with the pack's own decoded pixels and
 * the bbox edge is located on screen against MapLibre's projection.
 */
@RunWith(AndroidJUnit4::class)
class AvifRenderProofTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        const val TAG = "BushlineImagery"
        val WATER = listOf(0xa9, 0xcf, 0xe1)
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    private fun aerialSelected(): org.maplibre.android.maps.MapLibreMap {
        val state = ImageryProbe.awaitReady(rule.activity)
        assertTrue("imagery not ready on API ${Build.VERSION.SDK_INT}: $state", state is ImageryState.Ready)
        Log.i(TAG, "probe API ${Build.VERSION.SDK_INT} ${Build.MODEL}: ${(state as ImageryState.Ready).probeMillis} ms")
        rule.waitUntil(30_000) { RenderProbe.find(rule.activity.window.decorView) != null }
        val map = ImageryProbe.map(rule.activity)
        // The app's map draws the release, not this bundled pack, so the proof draws the pack itself over water.
        rule.waitUntil(30_000) { var loaded = false; ImageryProbe.onMain { loaded = map.style?.isFullyLoaded == true }; loaded }
        val pack = state.pack
        val style = """{"version":8,"sources":{"imagery":{"type":"raster","url":"pmtiles://file://${pack.file.absolutePath}","tileSize":${pack.manifest.styleTileSize}}},""" +
            """"layers":[{"id":"background","type":"background","paint":{"background-color":"#a9cfe1"}},""" +
            """{"id":"imagery-raster","type":"raster","source":"imagery","paint":{"raster-fade-duration":0}}]}"""
        ImageryProbe.onMain { map.setStyle(org.maplibre.android.maps.Style.Builder().fromJson(style)) }
        rule.waitUntil(10_000) { var has = false; ImageryProbe.onMain { has = map.style?.getLayer("imagery-raster") != null }; has }
        ImageryProbe.isolateImagery(map)
        return map
    }

    @Test fun drawsPackColoursAtTheirCoordinates() {
        val m = ImageryProbe.bundledManifest()
        assumeTrue("build has no imagery", m != null)
        val map = aerialSelected()
        assertEquals(3, m!!.colourChecks.size)
        for (c in m.colourChecks) {
            // 16.6 > 16.5, so MapLibre picks z18 tiles for this 256 px source.
            ImageryProbe.move(rule.activity, map, c.lat, c.lon, 16.6)
            val (x, y) = ImageryProbe.screen(map, c.lat, c.lon)
            val got = ImageryProbe.untilRendered(map, sample = { ImageryProbe.rgb(it, x, y) }) { ImageryProbe.maxDiff(it, c.rgb) <= 12 }
            Log.i(TAG, "colour ${c.name} at $x,$y expected ${c.rgb} got ${got.toList()}")
            assertTrue("${c.name}: expected ${c.rgb}, drew ${got.toList()}", ImageryProbe.maxDiff(got, c.rgb) <= 12)
        }
    }

    /**
     * Bbox edges over open sea: imagery inside, the vector water fill outside (alpha honoured). The
     * drawn half-crossing is compared with MapLibre's projection of the edge along each axis.
     */
    @Test fun transparentOutsideCoverageAndEdgesRegistered() {
        val m = ImageryProbe.bundledManifest()
        assumeTrue("build has no imagery", m != null)
        val map = aerialSelected()
        val b = m!!.bounds
        val edges = listOf(
            Edge("north", b.north, 173.066, dx = 0, dy = 1),
            Edge("south", b.south, 173.066, dx = 0, dy = -1),
            Edge("east", -40.9500, b.east, dx = -1, dy = 0),
        )
        for (e in edges) {
            ImageryProbe.move(rule.activity, map, e.lat, e.lon, 16.6)
            val (x, y) = ImageryProbe.screen(map, e.lat, e.lon)
            // Samples from 40 px outside to 40 px inside; (dx, dy) points inward on screen.
            fun scan(bmp: android.graphics.Bitmap) = (-40..40).map { i -> ImageryProbe.rgb(bmp, x + i * e.dx, y + i * e.dy, 0) }
            val line = ImageryProbe.untilRendered(map, sample = ::scan) {
                ImageryProbe.maxDiff(it.first(), WATER) <= 6 && ImageryProbe.maxDiff(it.last(), WATER) > 30
            }
            val inside = ImageryProbe.maxDiff(line.last(), WATER)
            assertTrue("${e.name}: outside should be the vector water fill: ${line.first().toList()}", ImageryProbe.maxDiff(line.first(), WATER) <= 6)
            assertTrue("${e.name}: inside should be imagery: ${line.last().toList()}", inside > 30)
            val raster = line.indexOfFirst { ImageryProbe.maxDiff(it, WATER) * 2 >= inside } - 40
            val ramp = line.count { ImageryProbe.maxDiff(it, WATER) in 6 until inside - 6 }
            // The same edge as a vector line in the same frame: MapLibre pixel-aligns raster layers, not lines.
            val vector = ImageryProbe.withEdgeLine(map, e) { bmp -> scan(bmp).withIndex().maxBy { (_, c) -> c[0] - c[1] - c[2] }.index - 40 }
            Log.i(TAG, "edge ${e.name}: raster half-crossing $raster px inward of projection, vector line $vector px, ramp $ramp px; " +
                line.mapIndexed { i, c -> "${i - 40}:${c.toList()}" }.filterIndexed { i, _ -> i in 34..46 }.joinToString(" "))
            // A coarser placeholder tile would blur the edge over many pixels.
            assertTrue("${e.name}: edge blurred over $ramp px, not drawn from z18", ramp <= 4)
            assertTrue("${e.name}: raster edge $raster px from its projection", kotlin.math.abs(raster) <= 3)
            assertTrue("${e.name}: raster edge $raster px from the vector edge $vector", kotlin.math.abs(raster - vector) <= 2)
        }
    }

    data class Edge(val name: String, val lat: Double, val lon: Double, val dx: Int, val dy: Int)
}
