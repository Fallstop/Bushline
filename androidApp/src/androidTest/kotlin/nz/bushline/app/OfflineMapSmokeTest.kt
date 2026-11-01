package nz.bushline.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * End to end on a device: installs and verifies the bundled pack, loads the offline style into
 * the real MapLibre renderer and checks it drew features, with MapLibre told it has no network.
 * The app may use the network for pack downloads; the renderer must not need it.
 */
@RunWith(AndroidJUnit4::class)
class OfflineMapSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        // Before the activity launches, so the style and every tile load under "no network".
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    @Test fun bundledPackRendersOfflineAndReportsCrosshairInsidePack() {
        rule.waitUntil(timeoutMillis = 30_000) { rule.onAllNodesWithText("Inside").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Offline map: included pack").assertIsDisplayed()
        assertTrue("no features rendered from local PMTiles", RenderProbe.renderedFeatureCount(rule.activity) > 0)
    }
}
