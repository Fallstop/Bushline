package nz.bushline.app

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.shared.tileapi.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Proof on the device renderer: MapLibre Native 13.7.1 draws published aerial AVIF tiles from an installed
 * area, offline, through the app's tile client and `imagery` source. Colours are compared with the platform's
 * own decode of the same bytes, and the survey's coverage edge is located on screen against MapLibre's
 * projection of the texel boundary in the tile's alpha plane.
 */
@RunWith(AndroidJUnit4::class)
class AvifRenderProofTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        const val TAG = "BushlineImagery"
        // At z18 a 512 px z18 tile is drawn at one texel per dp; GL linear filtering and premultiplication add rounding.
        const val MAX_BLOCK = 8
    }

    @Test fun drawsDecodedColoursAtTheirPlaceFromAnInstalledArea() {
        val map = ImageryProbe.settledMap(rule, rule.activity)
        AerialArea(rule.activity).use { area ->
            area.attach(map)
            for (t in AerialTiles.LAND) {
                val decoded = ImageryProbe.pixels(AerialTiles.decode(AerialTiles.bytes(t)))
                val (lat, lon) = AerialTiles.latLon(t, 256.0, 256.0)
                ImageryProbe.move(rule.activity, map, lat, lon, 18.0)
                fun blocks(b: Bitmap): List<Triple<Pair<Int, Int>, List<Int>, List<Int>>> {
                    val screen = ImageryProbe.pixels(b)
                    return (0 until 16).flatMap { by -> (0 until 16).mapNotNull { bx ->
                        val (lat0, lon0) = AerialTiles.latLon(t, bx * 32 + 4.0, by * 32 + 4.0); val (lat1, lon1) = AerialTiles.latLon(t, bx * 32 + 28.0, by * 32 + 28.0)
                        val (x0, y0) = ImageryProbe.screen(map, lat0, lon0); val (x1, y1) = ImageryProbe.screen(map, lat1, lon1)
                        if (x0 < 0 || y0 < 0 || x1 > b.width || y1 > b.height) return@mapNotNull null
                        Triple(bx to by, ImageryProbe.mean(decoded, 512, bx * 32 + 4, by * 32 + 4, bx * 32 + 28, by * 32 + 28), ImageryProbe.mean(screen, b.width, x0, y0, x1, y1))
                    } }
                }
                val result = ImageryProbe.untilRendered(map, sample = ::blocks) { r -> r.isNotEmpty() && r.all { ImageryProbe.maxDiff(it.second, it.third) <= MAX_BLOCK } }
                val worst = result.maxBy { ImageryProbe.maxDiff(it.second, it.third) }
                Log.i(TAG, "${t.z}-${t.x}-${t.y} z18: ${result.size} blocks; worst ${worst.first} decoded ${worst.second} drew ${worst.third}; " +
                    "mean diff %.2f".format(result.map { ImageryProbe.maxDiff(it.second, it.third) }.average()))
                assertTrue("only ${result.size} blocks visible", result.size >= 50)
                assertTrue("block ${worst.first}: decoded ${worst.second}, drew ${worst.third}", ImageryProbe.maxDiff(worst.second, worst.third) <= MAX_BLOCK)
            }
            assertTrue("no tile came from the installed area", area.served.get() > 0)
            assertEquals("server contacted after install", area.requestsAfterInstall, area.fake.requests.size)
        }
    }

    /**
     * Across the survey's corner: the style background outside (alpha honoured), imagery inside, and the
     * drawn half-crossing within 3 px of the projected texel boundary, sharp enough to be the z18 tile.
     */
    @Test fun transparentOutsideCoverageAndEdgesRegistered() {
        val map = ImageryProbe.settledMap(rule, rule.activity)
        val alpha = AerialTiles.decode(AerialTiles.bytes(AerialTiles.CORNER)).let { b -> IntArray(512 * 512).also { b.getPixels(it, 0, 512, 0, 0, 512, 512) } }
        fun transparent(x: Int, y: Int) = alpha[y * 512 + x] ushr 24 == 0
        // The first transparent texel along a row (vertical edge) and down a column (horizontal edge).
        val row = 450; val edgeX = (0 until 512).first { transparent(it, row) }
        val col = 400; val edgeY = (0 until 512).first { transparent(col, it) }
        val edges = listOf(
            Edge("vertical, row $row", AerialTiles.CORNER, edgeX.toDouble(), row + 0.5, dx = -1, dy = 0),
            Edge("horizontal, column $col", AerialTiles.CORNER, col + 0.5, edgeY.toDouble(), dx = 0, dy = -1),
        )
        AerialArea(rule.activity).use { area ->
            area.attach(map)
            for (e in edges) {
                val (lat, lon) = AerialTiles.latLon(e.tile, e.px, e.py)
                ImageryProbe.move(rule.activity, map, lat, lon, 18.0)
                val (x, y) = ImageryProbe.screen(map, lat, lon)
                // From 40 px outside to 40 px inside; (dx, dy) points inward, towards the imagery.
                fun scan(b: Bitmap) = (-40..40).map { i -> ImageryProbe.rgb(b, x + i * e.dx, y + i * e.dy, 0) }
                val line = ImageryProbe.untilRendered(map, sample = ::scan) {
                    ImageryProbe.maxDiff(it.first(), AerialTiles.BACKGROUND) <= 6 && ImageryProbe.maxDiff(it.last(), AerialTiles.BACKGROUND) > 30
                }
                val inside = ImageryProbe.maxDiff(line.last(), AerialTiles.BACKGROUND)
                val raster = line.indexOfFirst { ImageryProbe.maxDiff(it, AerialTiles.BACKGROUND) * 2 >= inside } - 40
                // The transition alone: from the last background pixel to the first near the imagery's own value.
                val diffs = line.map { ImageryProbe.maxDiff(it, AerialTiles.BACKGROUND) }
                val ramp = diffs.indexOfFirst { it >= inside * 0.8 } - diffs.indexOfLast { it <= 6 } - 1
                Log.i(TAG, "edge ${e.name} at texel ${e.px},${e.py}: half-crossing $raster px from the projection, ramp $ramp px; " +
                    line.mapIndexed { i, c -> "${i - 40}:${c.toList()}" }.filterIndexed { i, _ -> i in 34..46 }.joinToString(" "))
                assertTrue("${e.name}: outside should be the style background: ${line.first().toList()}", ImageryProbe.maxDiff(line.first(), AerialTiles.BACKGROUND) <= 6)
                assertTrue("${e.name}: inside should be imagery: ${line.last().toList()}", inside > 30)
                assertTrue("${e.name}: edge blurred over $ramp px, not drawn from z18", ramp <= 4)
                assertTrue("${e.name}: raster edge $raster px from its projection", abs(raster) <= 3)
            }
            assertEquals("server contacted after install", area.requestsAfterInstall, area.fake.requests.size)
        }
    }

    data class Edge(val name: String, val tile: Tile, val px: Double, val py: Double, val dx: Int, val dy: Int)
}
