package nz.bushline.app

import android.util.Log
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Measures how much of the real screen the map keeps in the default explore state: the screen
 * minus the bounds of every piece of chrome drawn over it (compass and layers buttons, locate, credit chip, plate).
 * The heading tape is not drawn while exploring: it appears only in heading-up mode or on a walk.
 */
@RunWith(AndroidJUnit4::class)
class MapSpaceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun exploreKeepsMostOfTheScreenForTheMap() {
        rule.waitForMap()
        rule.waitForIdle()
        assertTrue("no heading tape while exploring", rule.onAllNodes(androidx.compose.ui.test.hasTestTag("bezel")).fetchSemanticsNodes().isEmpty())
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val chrome = listOf(
            rule.onNodeWithTag("compass").fetchSemanticsNode().boundsInRoot,
            rule.onNodeWithTag("layers-button").fetchSemanticsNode().boundsInRoot,
            rule.onNodeWithTag("locate").fetchSemanticsNode().boundsInRoot,
            rule.onNodeWithContentDescription("Map data:", substring = true).fetchSemanticsNode().boundsInRoot,
            rule.onNodeWithTag("plate", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot,
        )
        val free = unobstructed(screen, chrome)
        val pct = 100 * free / (screen.width * screen.height)
        val d = rule.density.density
        Log.i("MapSpace", "screen ${screen.width / d}x${screen.height / d} dp, map ${"%.1f".format(pct)}%, " +
            "plate ${chrome[4].height / d} dp, chrome ${chrome.map { "${it.width / d}x${it.height / d}" }}")
        assertTrue("map keeps only $pct% of the screen", pct >= 65f)
    }

    /** Exact union area by sampling every 2 px row and column, adequate for a handful of rectangles. */
    private fun unobstructed(screen: Rect, rects: List<Rect>): Float {
        var free = 0
        var y = screen.top + 1f
        while (y < screen.bottom) {
            val row = rects.filter { y >= it.top && y < it.bottom }
            var x = screen.left + 1f
            while (x < screen.right) {
                if (row.none { x >= it.left && x < it.right }) free++
                x += 2f
            }
            y += 2f
        }
        return free * 4f
    }
}
