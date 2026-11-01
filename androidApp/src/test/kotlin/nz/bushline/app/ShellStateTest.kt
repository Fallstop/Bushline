package nz.bushline.app

import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.Tab
import nz.bushline.app.shell.grabLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellStateTest {
    @Test fun mapOpensAtPeekSoTheMapStaysDominant() {
        assertEquals(Detent.Peek, ShellState().detent)
        assertEquals(Detent.Peek, ShellState().selectTab(Tab.Sky).selectTab(Tab.Map).detent)
    }

    @Test fun grabCyclesThroughAllDetentsAndBack() {
        val s = ShellState()
        val seen = generateSequence(s) { it.cycleDetent() }.take(4).map { it.detent }.toList()
        assertEquals(listOf(Detent.Peek, Detent.Half, Detent.Full, Detent.Peek), seen)
        assertEquals("Show details", grabLabel(Detent.Peek))
        assertEquals("Collapse panel", grabLabel(Detent.Full))
    }

    @Test fun selectingTrackOpensRoutesAtPeekAndClearsHut() {
        val s = ShellState().selectHut("doc:H").selectTrack("doc:T")
        assertEquals(Tab.Routes, s.tab)
        assertEquals(Detent.Peek, s.detent)
        assertEquals("doc:T", s.selectedTrackId)
        assertNull(s.selectedHutId)
        assertEquals(Detent.Half, s.selectTrack(null).detent)
    }

    @Test fun creditsTakeFullHeightAndRestoreTabDefault() {
        val s = ShellState().toggleLayers().selectTab(Tab.Packs).toggleLayers().openCredits()
        assertTrue(s.creditsOpen)
        assertFalse(s.layersOpen)
        assertEquals(Detent.Full, s.detent)
        assertEquals(Detent.Half, s.closeCredits().detent)
    }

    @Test fun switchingTabsClosesOverlays() {
        val s = ShellState().toggleLayers().openCredits().selectTab(Tab.Routes)
        assertFalse(s.layersOpen)
        assertFalse(s.creditsOpen)
    }
}
