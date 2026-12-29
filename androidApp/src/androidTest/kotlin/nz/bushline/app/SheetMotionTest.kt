package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.MapSheet
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.SheetController
import nz.bushline.app.theme.AlidadeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** The sheet over pages of plain boxes, with the clock in the test's hands. */
@RunWith(AndroidJUnit4::class)
class SheetMotionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val sheet = SheetController()
    private var stack by mutableStateOf(listOf<Route>(Route.Home))
    private var detent by mutableStateOf(Detent.Peek)
    private var rows by mutableIntStateOf(2)
    private var presses = 0
    private var covered = 0
    private var onPress: () -> Unit = {}

    /** Home has a summary only, About ends half way, and the Library and the huts fill the screen, all to the same height. */
    private fun height(r: Route) = when (r) { Route.Home -> 10; Route.About -> 230; else -> 900 }

    private fun launch() {
        rule.setContent {
            AlidadeTheme {
                Box(Modifier.size(DpSize(400.dp, 800.dp))) {
                    MapSheet(sheet, stack, detent, { detent = it }, { covered = it }, 60) { r ->
                        PeekArea {
                            Spacer(Modifier.height(16.dp))
                            Box(Modifier.size(56.dp).testTag("button-$r").clickable { presses++; onPress() })
                        }
                        Box(Modifier.fillMaxWidth().height((height(r) + rows * 20).dp).testTag("body-$r"))
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun show(route: Route, at: Detent) { stack = if (route == Route.Home) listOf(route) else listOf(Route.Home, route); detent = at }

    /** Seen by the next frame, and not whenever the main thread gets to it. */
    private fun showNow(route: Route, at: Detent) = rule.runOnIdle { show(route, at); Snapshot.sendApplyNotifications() }

    private fun pull(tag: String, by: Float, steps: Int) = rule.onNodeWithTag(tag).performTouchInput {
        down(center)
        repeat(steps) { moveBy(Offset(0f, by), 16) }
        up()
    }

    private fun rests(what: String) {
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val at = sheet.drag.offset
        assertTrue("$what: the sheet is at $at", !at.isNaN())
        assertEquals("$what: ${sheet.drag.settledValue} of ${sheet.drag.anchors}", sheet.anchor(sheet.drag.settledValue)!!, at, 0.6f)
        assertEquals(what, sheet.top, at, 0.6f)
        assertEquals("$what: page", stack.last(), sheet.page)
        assertEquals("$what: settled", sheet.drag.settledValue, sheet.drag.targetValue)
        assertTrue("$what: still moving", !sheet.drag.isAnimationRunning)
        val asked = if (sheet.drag.anchors.hasPositionFor(detent)) detent else if (detent == Detent.Full && sheet.anchor(Detent.Half) != null) Detent.Half else Detent.Peek
        assertEquals("$what: asked for $detent", asked, sheet.drag.settledValue)
        assertEquals("$what: what the map is told", sheet.containerPx - at, covered.toFloat(), 1f)
    }

    @Test fun aButtonThatChangesThePageWhileTheSheetSettlesLeavesItAtTheHeightThePageAsksFor() {
        launch()
        for (tag in listOf("body-Library", "grab")) for (gap in listOf(48L, 96L, 240L)) for (next in listOf(Route.Home to Detent.Peek, Route.About to Detent.Half, Route.Hut("a") to Detent.Half, Route.Hut("a") to Detent.Full)) for (from in listOf(Detent.Full, Detent.Half)) {
            val what = "$tag $gap ${next.first} $from"
            show(Route.Library, from); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            onPress = { show(next.first, next.second) }
            pull(tag, if (from == Detent.Full) 18f else -18f, 6)
            rule.mainClock.advanceTimeBy(gap)
            val before = presses
            rule.onNodeWithTag("button-Library").performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(80)
            rule.onNodeWithTag("button-Library").performTouchInput { up() }
            rests(what)
            assertEquals("$what: pressed", before + 1, presses)
            assertEquals(what, next.second, sheet.drag.settledValue)
        }
    }

    private fun assertPresses(what: String, tag: String) {
        val before = presses
        repeat(3) {
            rule.onNodeWithTag(tag).performTouchInput { down(center); advanceEventTime(60); up() }
            rule.waitForIdle()
        }
        assertEquals("$what: presses that arrived", 3, presses - before)
    }

    @Test fun aPageThatGrowsUnderTheFingerWaitsForItAndKeepsItsButtons() {
        launch()
        for (tag in listOf("grab", "body-Library")) {
            show(Route.Library, Detent.Half); rows = 2; rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            val pulled = rule.onNodeWithTag(tag)
            pulled.performTouchInput { down(center); repeat(4) { moveBy(Offset(0f, -20f), 16) } }
            rule.runOnIdle { rows = 9 }
            rule.mainClock.advanceTimeBy(64)
            val held = sheet.top
            pulled.performTouchInput { moveBy(Offset(0f, -17f), 16) }
            rule.mainClock.advanceTimeBy(64)
            assertEquals("$tag: under the finger", held - 17f, sheet.top, 1f)
            pulled.performTouchInput { up() }
            rests(tag)
            assertPresses(tag, "button-Library")
        }
    }

    @Test fun aPageThatChangesWhileTheSheetSettlesKeepsItsButtons() {
        launch()
        for (tag in listOf("grab", "body-Library")) for (next in listOf(Route.Library, Route.About)) {
            show(Route.Library, Detent.Half); rows = 2; rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            pull(tag, -30f, 5)
            rule.mainClock.advanceTimeBy(64)
            rule.runOnIdle { if (next == Route.Library) rows = 9 else show(next, Detent.Half) }
            val what = "$tag, $next"
            rests(what)
            assertPresses(what, "button-$next")
        }
    }

    @Test fun theHandleStaysWithTheFingerWhileAListIsStillGliding() {
        launch()
        rows = 200
        for (up in listOf(true, false)) for (gap in listOf(32L, 240L)) {
            rule.mainClock.autoAdvance = true
            show(Route.Library, Detent.Full); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            val all = rule.onRoot()
            all.performTouchInput { down(Offset(100f, sheet.top + 700f)); repeat(5) { moveBy(Offset(0f, (if (up) -60f else 60f) + it), 16) }; up() }
            rule.mainClock.advanceTimeBy(gap)
            all.performTouchInput { down(Offset(100f, sheet.top + 20f)) }
            rule.mainClock.advanceTimeBy(48)
            all.performTouchInput { repeat(6) { moveBy(Offset(0f, 50f + it), 16) } }
            rule.mainClock.advanceTimeBy(32)
            val taken = sheet.top
            assertTrue("taken at $taken", taken > sheet.anchor(Detent.Full)!! + 100)
            rule.mainClock.advanceTimeBy(2_000)
            assertEquals("up $up after $gap", taken, sheet.top, 0.6f)
            all.performTouchInput { up() }
            rests("up $up after $gap")
        }
    }

    @Test fun aQuickFlickOnThePageMovesTheSheetOneStop() {
        launch()
        rows = 200
        for ((from, down, to) in listOf(Triple(Detent.Full, true, Detent.Half), Triple(Detent.Half, true, Detent.Peek),
            Triple(Detent.Half, false, Detent.Full), Triple(Detent.Peek, false, Detent.Half))) for (step in listOf(45f, 90f)) {
            val what = "from $from, down $down, $step"
            rule.mainClock.autoAdvance = true
            show(Route.Library, from); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onRoot().performTouchInput {
                down(Offset(100f, minOf(sheet.top + 260f, sheet.containerPx - 80f)))
                repeat(3) { moveBy(Offset(0f, (if (down) step else -step) + it), 16) }
                up()
            }
            rests(what)
            assertEquals(what, to, sheet.drag.settledValue)
        }
    }

    @Test fun aSwipeWhileTheListGlidesOnLeavesTheSheetWhereItWasPulled() {
        launch()
        rows = 200
        var page = 0
        for (from in listOf(Detent.Half, Detent.Peek)) for (gap in listOf(48L, 300L, 1_000L)) {
            val what = "from $from after $gap"
            rule.mainClock.autoAdvance = true
            show(Route.Hut("${page++}"), from); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            val all = rule.onRoot()
            all.performTouchInput { down(Offset(100f, sheet.top + 100f)) }
            var past = 0
            repeat(120) { i ->
                if (past < 3) all.performTouchInput { moveBy(Offset(0f, -45f - i % 5), 16) }
                if (sheet.top <= sheet.anchor(Detent.Full)!! + 0.5f) past++
            }
            assertTrue("$what: pulled into the list", past >= 3)
            all.performTouchInput { up() }
            rule.mainClock.advanceTimeBy(gap)
            all.performTouchInput { down(Offset(100f, sheet.top + 500f)) }
            rule.mainClock.advanceTimeBy(48)
            all.performTouchInput { repeat(6) { moveBy(Offset(0f, -50f - it), 16) }; up() }
            rests(what)
            assertEquals(what, Detent.Full, sheet.drag.settledValue)
        }
    }

    @Test fun aFingerThatOnlyRestsOnTheSheetDoesNotKeepItFromSettling() {
        launch()
        for (tag in listOf("body-Library", "grab")) for (firstGoesFirst in listOf(true, false)) {
            val what = "$tag $firstGoesFirst"
            rule.mainClock.autoAdvance = true
            show(Route.Library, Detent.Half); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            val body = rule.onNodeWithTag("body-Library")
            body.performTouchInput { down(0, Offset(200f, 100f)); repeat(5) { moveBy(0, Offset(0f, -30f - it), 16) } }
            rule.onRoot().performTouchInput { down(1, Offset(60f, sheet.top + (if (tag == "grab") 20f else 260f))) }
            rule.mainClock.advanceTimeBy(48)
            rule.onRoot().performTouchInput { up(if (firstGoesFirst) 0 else 1) }
            rule.mainClock.advanceTimeBy(300)
            rule.onRoot().performTouchInput { up(if (firstGoesFirst) 1 else 0) }
            rests(what)
        }
    }

    @Test fun aPageAskedForInAnyFrameOfTheWayGetsItsHeight() {
        launch()
        for (frame in 0 until 40) {
            rule.mainClock.autoAdvance = true
            show(Route.Hut("a"), Detent.Peek); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            showNow(Route.Hut("a"), Detent.Half)
            rule.mainClock.advanceTimeBy(frame * 16L)
            showNow(Route.Hut("b"), Detent.Half)
            rests("frame $frame")
        }
    }

    @Test fun aPageLeftInAnyFrameOfItsListsGlideStaysLeft() {
        launch()
        rows = 200
        var page = 0
        for (frame in 0 until 40) {
            rule.mainClock.autoAdvance = true
            show(Route.Hut("${page++}"), Detent.Full); rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            rule.onRoot().performTouchInput { down(Offset(100f, sheet.top + 700f)); repeat(5) { moveBy(Offset(0f, -12f - it), 16) }; up() }
            rule.mainClock.advanceTimeBy(frame * 16L)
            showNow(Route.Hut("below"), Detent.Half)
            rests("frame $frame")
            assertEquals("frame $frame", Detent.Half, detent)
        }
    }

    @Test fun aPageReturnedToBeforeItHasSlidAwayGetsItsHeightBack() {
        launch()
        for ((r, d) in listOf(Route.About to Detent.Half, Route.Library to Detent.Full)) {
            show(Route.Home, Detent.Peek); rule.waitForIdle()
            val home = sheet.top
            rule.mainClock.autoAdvance = false
            rule.runOnIdle { show(r, d) }
            rule.mainClock.advanceTimeBy(140)
            rule.runOnIdle { show(Route.Home, Detent.Peek) }
            rests("$r")
            assertEquals(home, sheet.top, 0.6f)
        }
    }

    @Test fun aTouchThatIsNoPullLetsTheSheetSettleOn() {
        launch()
        show(Route.Library, Detent.Half); rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        pull("grab", -60f, 8)
        rule.mainClock.advanceTimeBy(48)
        val body = rule.onNodeWithTag("body-Library")
        body.performTouchInput { down(center) }
        rule.mainClock.advanceTimeByFrame()
        val held = sheet.drag.offset
        rule.mainClock.advanceTimeBy(400)
        assertEquals("held under the finger", held, sheet.drag.offset, 0f)
        assertTrue("on its way", held > sheet.anchor(Detent.Full)!! + 5)
        body.performTouchInput { up() }
        rests("released")
        assertEquals(Detent.Full, sheet.drag.settledValue)
        assertEquals(Detent.Full, detent)
    }

    @Test fun whateverHappensTheSheetRestsAtAHeightOfItsPage() {
        launch()
        val pages = listOf(Route.Home to Detent.Peek, Route.About to Detent.Half, Route.Library to Detent.Half, Route.Library to Detent.Full,
            Route.Hut("a") to Detent.Half, Route.Hut("b") to Detent.Full, Route.Hut("b") to Detent.Peek)
        val bad = mutableListOf<String>()
        for (seed in 0 until 60) {
            val random = Random(seed)
            val log = mutableListOf<String>()
            onPress = { val (r, d) = pages[random.nextInt(pages.size)]; log += "press $r $d"; show(r, d); Snapshot.sendApplyNotifications() }
            rule.mainClock.autoAdvance = false
            repeat(7) {
                val page = stack.last()
                when (random.nextInt(8)) {
                    0, 1 -> { val by = random.nextInt(-60, 60).toFloat(); log += "pull page $by"; pull("body-$page", by, random.nextInt(2, 8)) }
                    2 -> { val by = random.nextInt(-60, 60).toFloat(); log += "pull handle $by"; pull("grab", by, random.nextInt(2, 8)) }
                    3, 4 -> {
                        rule.onNodeWithTag("button-$page").performTouchInput { down(center) }
                        rule.mainClock.advanceTimeBy(random.nextLong(16, 120))
                        rule.onNodeWithTag("button-$page").performTouchInput { up() }
                    }
                    5 -> { val (r, d) = pages[random.nextInt(pages.size)]; log += "show $r $d"; showNow(r, d) }
                    6 -> { log += "rows"; rule.runOnIdle { rows = random.nextInt(0, 12) } }
                    else -> { val d = Detent.entries[random.nextInt(3)]; log += "ask $d"; rule.runOnIdle { detent = d } }
                }
                // A page has to be there before the next step can touch it.
                val gap = random.nextLong(32, 400)
                log += "$gap"
                rule.mainClock.advanceTimeBy(gap)
            }
            try { rests("seed $seed: $log") } catch (e: AssertionError) { bad += e.message!!; show(Route.Home, Detent.Peek); rule.waitForIdle() }
        }
        assertEquals("", bad.joinToString("\n"))
    }
}
