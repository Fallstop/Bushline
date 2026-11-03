package nz.bushline.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * End to end on a device built without a server: there is no verified release, so the map must
 * say so. DocOfflineRenderTest covers DOC data drawing from local files with no network.
 */
@RunWith(AndroidJUnit4::class)
class OfflineMapSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        // Before the activity launches, so the style and every source load under "no network".
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    /** With no bundled pack, a phone that never fetched a release has no basemap and says so. */
    @Test fun withoutAReleaseTheMapSaysSo() {
        rule.waitForMap()
        val tiles = (rule.activity.application as BushlineApplication).graph.tiles
        rule.waitUntil(10_000) { tiles.loaded.value }
        // A release persisted by an earlier build with a server stays on the device; then this case is not testable there.
        assumeTrue("a stored release is on this device", tiles.release.value == null)
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("no-map").assertExists() }.isSuccess }
        rule.onNodeWithTag("no-map").assertIsDisplayed()
        rule.onNodeWithContentDescription("Map with no basemap", substring = true).assertExists()
    }
}
