package nz.bushline.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.AfterClass
import org.junit.Assert.assertEquals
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

    /** With no bundled pack, a phone that never fetched a release has no map and no DOC data, and says so. */
    @Test fun withoutAReleaseTheMapSaysSoAndDrawsStoredDocDataOffline() {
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
        ImageryProbe.move(rule.activity, map, -40.96, 173.05, 13.0)
        val stored = (rule.activity.application as BushlineApplication).graph.doc.value != null
        val drawn = RenderProbe.renderedFeatureCount(rule.activity, layers = arrayOf("doc-track", "doc-hut", "doc-campsite"))
        // A national snapshot stored by an earlier run draws offline; with none there is nothing to draw.
        if (stored) assertTrue("no DOC features rendered from the stored snapshot", drawn > 0) else assertEquals(0, drawn)
    }
}
