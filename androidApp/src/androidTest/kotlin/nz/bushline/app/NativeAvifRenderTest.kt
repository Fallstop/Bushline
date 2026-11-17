package nz.bushline.app

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Tests MapLibre's native decoder/render path without using Android's AVIF decoder as its oracle.
 * Desktop alpha boundaries and opaque RGB blocks are bound to the fixture's exact SHA-256.
 * Fixture installation is outside timings; installed bytes are offline, caches are not flushed.
 */
@RunWith(AndroidJUnit4::class)
class NativeAvifRenderTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val reference by lazy {
        JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("aerial/desktop-reference.json")
            .bufferedReader().use { it.readText() })
    }

    @Test fun nativeDecoderPreservesCoverageAndColour() {
        org.junit.Assume.assumeTrue("Opt in with -e nativeAvifValidation true",
            InstrumentationRegistry.getArguments().getString("nativeAvifValidation") == "true")
        assertTrue("Native validation requires -Pbushline.nativeAvif=true", BuildConfig.NATIVE_AVIF)
        verifyReferences()
        val map = ImageryProbe.settledMap(rule, rule.activity)
        ImageryProbe.onMain {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(map.cameraPosition).bearing(0.0).tilt(0.0).build()))
        }
        AerialArea(rule.activity).use { area ->
            val started = SystemClock.elapsedRealtime()
            area.attach(map)
            val corner = AerialTiles.CORNER
            val first = AerialTiles.latLon(corner, 225.0, 450.5)
            val firstIdle = ImageryProbe.move(rule.activity, map, first.first, first.second, 18.0)
            val styleToIdle = SystemClock.elapsedRealtime() - started
            checkEdges(map)
            val edgesVerified = SystemClock.elapsedRealtime() - started
            checkLandColours(map)
            Log.i(TAG, JSONObject().put("kind", "initial").put("model", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
                .put("reference", reference.getString("generator")).put("cameraToIdleMs", firstIdle)
                .put("styleToIdleMs", styleToIdle).put("sixEdgesVerifiedAfterMs", edgesVerified)
                .put("conditions", "fresh fixture style, installed local tiles; native caches retained; snapshots poll at 200ms")
                .toString())
            repeat(2) { pass ->
                val times = AerialTiles.ALL.map { tile ->
                    val (lat, lon) = AerialTiles.latLon(tile, 256.0, 256.0)
                    ImageryProbe.move(rule.activity, map, lat, lon, 18.0)
                }
                val sorted = times.sorted()
                Log.i(TAG, JSONObject().put("kind", "panToIdle").put("pass", pass).put("samplesMs", org.json.JSONArray(times))
                    .put("medianMs", sorted[sorted.size / 2]).put("maxMs", sorted.last())
                    .put("conditions", "six fixed z18 views; map idle includes empty surrounding tiles; repeated after correctness warmup")
                    .toString())
            }
            assertTrue("no fixture tile reached the renderer", area.served.get() > 0)
            assertEquals("network contacted after fixture install", area.requestsAfterInstall, area.fake.requests.size)
        }
    }

    private fun verifyReferences() {
        for (tile in AerialTiles.ALL) {
            val bytes = AerialTiles.bytes(tile)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val key = "${tile.z}-${tile.x}-${tile.y}"
            assertEquals("regenerate desktop reference for $key", reference.getJSONObject("tiles").getJSONObject(key).getString("sha256"), hash)
        }
        val corner = reference.getJSONObject("tiles").getJSONObject("18-254468-169511")
        assertTrue("reference must contain uncovered pixels", corner.getInt("alphaZeroPixels") > 40_000)
    }

    private fun checkEdges(map: MapLibreMap) {
        val edges = reference.getJSONArray("cornerEdges")
        for (n in 0 until edges.length()) {
            val edge = edges.getJSONObject(n)
            val name = edge.getString("name")
            val (lat, lon) = AerialTiles.latLon(AerialTiles.CORNER, edge.getDouble("px"), edge.getDouble("py"))
            ImageryProbe.move(rule.activity, map, lat, lon, 18.0)
            val (x, y) = ImageryProbe.screen(map, lat, lon)
            fun scan(bitmap: Bitmap): List<IntArray> = (-40..40).map { i ->
                ImageryProbe.rgb(bitmap, x + i * edge.getInt("dx"), y + i * edge.getInt("dy"), 0)
            }
            val line = ImageryProbe.untilRendered(map, timeoutMs = 10_000, sample = ::scan) {
                ImageryProbe.maxDiff(it.first(), AerialTiles.BACKGROUND) <= 6 && ImageryProbe.maxDiff(it.last(), AerialTiles.BACKGROUND) > 30
            }
            val differences = line.map { ImageryProbe.maxDiff(it, AerialTiles.BACKGROUND) }
            val inside = differences.last()
            assertTrue("$name: outside coverage must reveal magenta, got ${line.first().toList()}", differences.first() <= 6)
            assertTrue("$name: covered texels must draw imagery, got ${line.last().toList()}", inside > 30)
            val crossing = differences.indexOfFirst { it * 2 >= inside } - 40
            val ramp = differences.indexOfFirst { it >= inside * 0.8 } - differences.indexOfLast { it <= 6 } - 1
            Log.i(TAG, "edge $name crossingOffsetPx=$crossing rampPx=$ramp outside=${line.first().toList()} inside=${line.last().toList()}")
            assertTrue("$name: half-crossing $crossing px from independently decoded alpha boundary", abs(crossing) <= 3)
            assertTrue("$name: alpha edge ramp $ramp px", ramp in 0..4)
        }
    }

    private fun checkLandColours(map: MapLibreMap) {
        for (tile in AerialTiles.LAND) {
            val key = "${tile.z}-${tile.x}-${tile.y}"
            val blocks = reference.getJSONObject("tiles").getJSONObject(key).getJSONArray("blocks")
            val (lat, lon) = AerialTiles.latLon(tile, 256.0, 256.0)
            ImageryProbe.move(rule.activity, map, lat, lon, 18.0)
            fun differences(bitmap: Bitmap): List<Int> {
                val pixels = ImageryProbe.pixels(bitmap)
                return (0 until blocks.length()).mapNotNull { n ->
                    val b = blocks.getJSONObject(n)
                    val h = b.getInt("half")
                    val lower = AerialTiles.latLon(tile, b.getDouble("cx") - h, b.getDouble("cy") - h)
                    val upper = AerialTiles.latLon(tile, b.getDouble("cx") + h, b.getDouble("cy") + h)
                    val (x0, y0) = ImageryProbe.screen(map, lower.first, lower.second)
                    val (x1, y1) = ImageryProbe.screen(map, upper.first, upper.second)
                    if (x0 < 0 || y0 < 0 || x1 > bitmap.width || y1 > bitmap.height) return@mapNotNull null
                    val expected = b.getJSONArray("rgb").let { rgb -> (0..2).map(rgb::getInt) }
                    ImageryProbe.maxDiff(expected, ImageryProbe.mean(pixels, bitmap.width, x0, y0, x1, y1))
                }
            }
            val result = ImageryProbe.untilRendered(map, sample = ::differences) { it.size >= 2 && it.all { d -> d <= 8 } }
            Log.i(TAG, "colour $key blockDiffs=$result")
            assertTrue("$key: fewer than two reference blocks visible", result.size >= 2)
            assertTrue("$key: desktop RGB block differences $result", result.all { it <= 8 })
        }
    }

    companion object { const val TAG = "NativeAvifRender" }
}
