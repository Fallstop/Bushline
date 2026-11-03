package nz.bushline.app

import nz.bushline.app.shell.FirstRun
import nz.bushline.app.shell.Refusals
import nz.bushline.app.tracking.LocationAccess.APPROXIMATE
import nz.bushline.app.tracking.LocationAccess.NONE
import nz.bushline.app.tracking.LocationAccess.PRECISE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskingTest {
    @Test fun aDismissedDialogIsNotARefusalForGood() {
        val r = Refusals()
        assertFalse("dismissed once", r.blocked(NONE, NONE, rationale = false))
        assertTrue("Android answered without asking", r.blocked(NONE, NONE, rationale = false))
    }

    @Test fun denyingTwiceStopsAndroidAsking() {
        val r = Refusals()
        assertFalse(r.blocked(NONE, NONE, rationale = true))
        assertTrue(r.blocked(NONE, NONE, rationale = false))
    }

    @Test fun approximateFromNothingStillOffersTheUpgradeAndOneQuietUpgradeRefusalMayBeADismissal() {
        val r = Refusals()
        assertFalse(r.blocked(NONE, APPROXIMATE, rationale = false))
        assertFalse("upgrade dialog dismissed", r.blocked(APPROXIMATE, APPROXIMATE, rationale = false))
        assertTrue("Android answered without asking", r.blocked(APPROXIMATE, APPROXIMATE, rationale = false))
    }

    @Test fun preciseAndSettingsStartAgain() {
        val r = Refusals()
        r.blocked(NONE, NONE, rationale = true)
        assertFalse(r.blocked(NONE, PRECISE, rationale = false))
        assertFalse(r.blocked(NONE, NONE, rationale = false))
        r.backFromSettings()
        assertTrue("a quiet refusal after Settings means nothing changed", r.blocked(NONE, NONE, rationale = false))
    }

    @Test fun afterSettingsOneQuietUpgradeRefusalIsEnough() {
        val r = Refusals()
        r.backFromSettings()
        assertTrue(r.blocked(APPROXIMATE, APPROXIMATE, rationale = false))
    }

    @Test fun theCountSurvivesARestart() {
        var saved = false to 0
        val first = Refusals { d, q -> saved = d to q }
        first.blocked(NONE, NONE, rationale = true)
        val next = Refusals(saved.first, saved.second)
        assertTrue("denied before the restart, so one quiet refusal now is final", next.blocked(NONE, NONE, rationale = false))
    }

    @Test fun welcomeIsForNewInstallsUntilLeft() {
        assertFalse("new install", FirstRun.welcomed(null, hasSavedCamera = false))
        assertTrue("installed before the welcome existed", FirstRun.welcomed(null, hasSavedCamera = true))
        assertFalse("closed before leaving the welcome", FirstRun.welcomed(false, hasSavedCamera = true))
        assertTrue(FirstRun.welcomed(true, hasSavedCamera = false))
    }
}
