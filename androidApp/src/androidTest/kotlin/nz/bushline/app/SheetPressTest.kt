package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SheetPressTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun lost(moves: (Captured) -> Unit): List<Int> {
        val c = rule.launchChrome(ShellState(camera = CameraReadout(LatLon(-40.95, 173.05), 13.0, 0.0, 9.5), detent = Detent.Peek), window = DpSize(400.dp, 860.dp))
        rule.waitForIdle()
        val lost = mutableListOf<Int>()
        for (gap in 48..720 step 96) {
            rule.mainClock.autoAdvance = false
            moves(c)
            rule.mainClock.advanceTimeBy(gap.toLong(), ignoreFrameDuration = false)
            val x = rule.onNodeWithContentDescription("Close Library")
            x.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(64)
            x.performTouchInput { up() }
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
            if (c.state!!.route != Route.Home) {
                lost += gap
                rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
                rule.waitForIdle()
            }
        }
        return lost
    }

    @Test fun closeWorksWhileThePageStillOpens() {
        assertEquals(emptyList<Int>(), lost {
            rule.onNodeWithTag("library").performClick()
            rule.mainClock.advanceTimeBy(48)
        })
    }

    @Test fun closeWorksAfterAPullOnTheHandle() {
        assertEquals(emptyList<Int>(), lost {
            rule.mainClock.autoAdvance = true
            rule.onNodeWithTag("library").performClick()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithTag("grab").performTouchInput {
                down(center)
                repeat(6) { moveBy(Offset(0f, -30f), 16) }
                up()
            }
            rule.mainClock.advanceTimeByFrame()
        })
    }

    private fun afterDragOnThePage(dy: Float, steps: Int) = lost {
        rule.mainClock.autoAdvance = true
        rule.onNodeWithTag("library").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Close Library").performTouchInput {
            down(Offset(center.x - 500f, center.y + 40f))
            repeat(steps) { moveBy(Offset(0f, dy), 16) }
            up()
        }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test fun closeWorksAfterAPullUpOnThePage() = assertEquals(emptyList<Int>(), afterDragOnThePage(-25f, 8))
    @Test fun closeWorksAfterASmallPullDownOnThePage() = assertEquals(emptyList<Int>(), afterDragOnThePage(20f, 6))

    /** The sheet stays under the finger, also when it was still settling from the pull before. */
    private fun follows(first: String, second: String) {
        rule.launchChrome(ShellState(camera = CameraReadout(LatLon(-40.95, 173.05), 13.0, 0.0, 9.5), detent = Detent.Half), window = DpSize(400.dp, 860.dp))
        rule.onNodeWithTag("library").performClick()
        rule.waitForIdle()
        fun top() = rule.onNodeWithTag("plate").fetchSemanticsNode().positionInRoot.y
        // On the screen, not on a node: the nodes move with the sheet.
        fun on(place: String) = if (place == "handle") rule.onNodeWithTag("grab").fetchSemanticsNode().boundsInRoot.center
            else rule.onNodeWithContentDescription("Close Library").fetchSemanticsNode().boundsInRoot.let { Offset(it.left - 300f, it.bottom + 20f) }
        rule.mainClock.autoAdvance = false
        val one = on(first)
        rule.onRoot().performTouchInput { down(one); repeat(8) { moveBy(Offset(0f, 25f), 16) }; up() }
        rule.mainClock.advanceTimeBy(96)
        val two = on(second)
        rule.onRoot().performTouchInput { down(two); repeat(4) { moveBy(Offset(0f, 25f), 16) } }
        rule.mainClock.advanceTimeBy(32)
        val from = top()
        var finger = 0f
        // Uneven steps, as a finger's are: Compose drops a move that leaves the finger where it was within the node.
        for (step in listOf(12f, 9f, 14f, 11f, 15f, 10f)) {
            rule.onRoot().performTouchInput { moveBy(Offset(0f, step), 16) }
            rule.mainClock.advanceTimeBy(32)
            finger += step
            assertEquals("$first then $second, after $finger", from + finger, top(), 1.5f)
        }
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    @Test fun aSecondPullOnThePageIsFollowed() = follows("page", "page")
    @Test fun aPullOnThePageAfterOneOnTheHandleIsFollowed() = follows("handle", "page")
    @Test fun aPullOnTheHandleAfterOneOnThePageIsFollowed() = follows("page", "handle")
    @Test fun aSecondPullOnTheHandleIsFollowed() = follows("handle", "handle")
}
