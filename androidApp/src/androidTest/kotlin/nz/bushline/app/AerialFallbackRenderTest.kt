package nz.bushline.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.visibility

/** Checks the production fallback's first activation without Android's AVIF decoder as an oracle. */
@RunWith(AndroidJUnit4::class)
class AerialFallbackRenderTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val preferences = object : ExternalResource() {
        private lateinit var prefs: SharedPreferences
        private var saved: String? = null
        override fun before() {
            prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("map", Context.MODE_PRIVATE)
            saved = prefs.getString("camera", null)
        }
        override fun after() {
            prefs.edit().apply { if (saved == null) remove("camera") else putString("camera", saved) }.commit()
        }
    }
    @get:Rule val rule: RuleChain = RuleChain.outerRule(preferences).around(compose)

    @Test fun finestChildAndCoarserUnderlayBothDrawAcrossThreshold() {
        assumeTrue("Opt in with -e nativeAvifValidation true",
            InstrumentationRegistry.getArguments().getString("nativeAvifValidation") == "true")
        assertTrue("Requires -Pbushline.nativeAvif=true", BuildConfig.NATIVE_AVIF)
        val map = ImageryProbe.settledMap(compose, compose.activity)
        ImageryProbe.onMain {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(map.cameraPosition).bearing(0.0).tilt(0.0).build()))
        }
        AerialFallbackArea(compose.activity).use { area ->
            verifyAssets(area)
            area.attach(map)
            move(map, 17.4)
            verify(map, "below threshold: parent through main", PARENT_INSIDE, PARENT_OUTSIDE)
            show(map, main = false, fallback = true)
            verify(map, "below threshold: fallback inactive", AerialTiles.BACKGROUND, AerialTiles.BACKGROUND)
            show(map, main = true, fallback = true)
            verify(map, "below threshold: main restored", PARENT_INSIDE, PARENT_OUTSIDE)

            move(map, 17.6)
            verify(map, "above threshold: child plus parent underlay", CHILD_INSIDE, PARENT_OUTSIDE)
            show(map, main = true, fallback = false)
            verify(map, "child only: uncovered pixels are transparent", CHILD_INSIDE, AerialTiles.BACKGROUND)
            show(map, main = false, fallback = true)
            verify(map, "parent only: distinct from child", PARENT_INSIDE, PARENT_OUTSIDE)
            show(map, main = true, fallback = true)
            verify(map, "both restored", CHILD_INSIDE, PARENT_OUTSIDE)
            move(map, 17.4)
            verify(map, "zoom back below threshold", PARENT_INSIDE, PARENT_OUTSIDE)
            assertTrue("both zooms must be read from installed archives", area.served.containsAll(listOf(area.parent, area.child)))
            assertEquals("fixture rendering contacted network", area.requestsAfterInstall, area.fake.requests.size)
        }
    }

    private fun verifyAssets(area: AerialFallbackArea) {
        val reference = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("aerial/desktop-reference.json")
            .bufferedReader().use { it.readText() }).getJSONObject("tiles")
        listOf(area.child, area.parentBytesFrom).forEach { tile ->
            val item = reference.getJSONObject("${tile.z}-${tile.x}-${tile.y}")
            assertEquals("fixture bytes changed", item.getString("sha256"), TileApiFixture.sha(AerialTiles.bytes(tile)))
            if (tile == area.parentBytesFrom) assertEquals("parent must be opaque", 0, item.getInt("alphaZeroPixels"))
        }
    }

    private fun move(map: MapLibreMap, zoom: Double) {
        val at = AerialTiles.latLon(AerialTiles.CORNER, 235.5, 450.5)
        ImageryProbe.move(compose.activity, map, at.first, at.second, zoom)
    }

    private fun show(map: MapLibreMap, main: Boolean, fallback: Boolean) = ImageryProbe.onMain {
        val style = checkNotNull(map.style)
        checkNotNull(style.getLayer("imagery-raster")).setProperties(visibility(if (main) Property.VISIBLE else Property.NONE))
        checkNotNull(style.getLayer("imagery-fallback-raster")).setProperties(visibility(if (fallback) Property.VISIBLE else Property.NONE))
    }

    private fun verify(map: MapLibreMap, label: String, inside: List<Int>, outside: List<Int>) {
        val points = listOf(190.5, 280.5).map { px ->
            val at = AerialTiles.latLon(AerialTiles.CORNER, px, 450.5)
            ImageryProbe.screen(map, at.first, at.second)
        }
        fun sample(bitmap: Bitmap): List<IntArray> = points.map { (x, y) ->
            check(x in 3 until bitmap.width - 3 && y in 3 until bitmap.height - 3) { "fixture samples outside viewport" }
            ImageryProbe.rgb(bitmap, x, y, 2)
        }
        val expected = listOf(inside, outside)
        val actual = ImageryProbe.untilRendered(map, sample = ::sample) { values ->
            values.indices.all { ImageryProbe.maxDiff(values[it], expected[it]) <= 12 }
        }
        Log.i("AerialFallback", "$label: ${actual.map { it.toList() }}")
        actual.indices.forEach { n ->
            assertTrue("$label sample$n expected=${expected[n]} actual=${actual[n].toList()}",
                ImageryProbe.maxDiff(actual[n], expected[n]) <= 12)
        }
    }

    companion object {
        // avifdec 1.4.2 desktop PNGs (same provenance/hashes as desktop-reference.json): child
        // texels (190,450)/(280,450); synthetic parent's (95,481)/(140,481). No resampled asset.
        private val CHILD_INSIDE = listOf(43, 63, 70)
        private val PARENT_INSIDE = listOf(176, 173, 164)
        private val PARENT_OUTSIDE = listOf(173, 169, 160)
    }
}
