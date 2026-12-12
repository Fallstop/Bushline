package nz.bushline.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.core.app.ApplicationProvider

/**
 * End to end with the tile client offline, on a fresh device or one that kept a release: the map
 * must reach idle (offline misses load as empty tiles), say so when a build without a server has no release, and draw
 * stored DOC data when there is some. DocOfflineRenderTest covers DOC drawing on a fresh device.
 */
@RunWith(AndroidJUnit4::class)
class OfflineMapSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        private fun tiles() = ApplicationProvider.getApplicationContext<BushlineApplication>().graph.tiles
        // Before the activity launches, so the style and every tile load offline.
        @JvmStatic @BeforeClass fun offline() { tiles().offlineForTest = true }
        @JvmStatic @AfterClass fun restore() { tiles().offlineForTest = false }
    }

    @Test fun offlineTheMapGoesIdleAndSaysWhenItHasNoRelease() {
        rule.waitForMap()
        val tiles = tiles()
        rule.waitUntil(10_000) { tiles.loaded.value }
        // A build with an origin may still fetch a release at start-up (offlineForTest only covers tiles), so the
        // notice is checked only where no release can arrive.
        if (tiles.origin == null && tiles.release.value == null) {
            rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("map-status").assertExists() }.isSuccess }
            rule.onNodeWithTag("map-status").assertIsDisplayed()
            rule.onNodeWithContentDescription("Map, overview only", substring = true).assertExists()
        }
        // The app sets its style on the frame clock this rule drives; move() below does not drive it.
        val map = ImageryProbe.settledMap(rule, rule.activity)
        // Anchorage, where national DOC has tracks and huts. move() fails unless the map reaches idle.
        ImageryProbe.move(rule.activity, map, -40.96, 173.05, 13.0)
        if (ApplicationProvider.getApplicationContext<BushlineApplication>().graph.doc.value != null) {
            val doc = arrayOf("doc-track", "doc-hut", "doc-campsite")
            // On first use the snapshot can arrive before its GeoJSON files are ready. Advance
            // Compose frames while waiting so MapHost can attach them to the loaded style.
            rule.waitUntil("DOC features rendered from local files", 30_000) {
                RenderProbe.renderedFeatureCount(rule.activity, timeoutMs = 200, layers = doc) > 0
            }
        }
    }
}
