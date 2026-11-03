package nz.bushline.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * End to end on a device built without a server: there is no verified release, so the map must
 * say so, and DOC data must still render from its local files with MapLibre told it has no network.
 */
@RunWith(AndroidJUnit4::class)
class OfflineMapSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        // Before the activity launches, so the style and every source load under "no network".
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    @Test fun withoutAReleaseTheMapSaysSoAndStillDrawsDocDataOffline() {
        rule.waitForMap()
        val tiles = (rule.activity.application as BushlineApplication).graph.tiles
        rule.waitUntil(10_000) { tiles.loaded.value }
        // A release persisted by an earlier build with a server stays on the device; then there is a map.
        if (tiles.release.value == null) {
            rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("no-map").assertExists() }.isSuccess }
            rule.onNodeWithTag("no-map").assertIsDisplayed()
            rule.onNodeWithContentDescription("Map with no basemap", substring = true).assertExists()
        }
        val map = ImageryProbe.map(rule.activity)
        // Anchorage: the bundled demo tracks are there, and so are national ones.
        ImageryProbe.move(rule.activity, map, -40.96, 173.05, 13.0)
        val doc = arrayOf("doc-track", "doc-hut", "doc-campsite")
        assertTrue("no DOC features rendered from local files", RenderProbe.renderedFeatureCount(rule.activity, layers = doc) > 0)
    }
}
