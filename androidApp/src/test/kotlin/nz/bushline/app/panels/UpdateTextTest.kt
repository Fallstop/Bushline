package nz.bushline.app.panels

import nz.bushline.app.update.AppRelease
import nz.bushline.app.update.UpdatePhase
import nz.bushline.app.update.UpdateProblem
import nz.bushline.app.update.UpdateUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateTextTest {
    private val release = AppRelease("0.1.0", 12, 10012, "", 37_430_449, "", "")
    private val now = 1_798_500_000_000L
    private val day = 24 * 60 * 60_000L
    private fun text(ui: UpdateUi, walking: Boolean = false) = UpdateText.title(ui) to UpdateText.detail(ui, walking, now)

    @Test fun `says how the update stands`() {
        assertEquals("Not checked yet" to null, text(UpdateUi()))
        assertEquals("Up to date" to "Checked today", text(UpdateUi(checkedAt = now)))
        assertEquals("Up to date" to "Checked yesterday", text(UpdateUi(checkedAt = now - day)))
        assertEquals("Up to date" to "Checked 3 days ago", text(UpdateUi(checkedAt = now - 3 * day)))
        // The phone's clock was set back since.
        assertEquals("Up to date" to "Checked today", text(UpdateUi(checkedAt = now + 3 * day)))
        assertEquals("Version 0.1.0 (12) available" to "Will download on an unmetered network", text(UpdateUi(release = release)))
        assertEquals("Version 0.1.0 (12) available" to null, text(UpdateUi(automatic = false, release = release)))
        assertEquals("Downloading 12.0 MB of 37.4 MB" to null, text(UpdateUi(release = release, phase = UpdatePhase.Downloading(12_000_000))))
        val ready = UpdateUi(release = release, phase = UpdatePhase.Ready)
        assertEquals("Bushline closes while installing.", text(ready).second)
        assertEquals("End the current walk before installing.", text(ready, walking = true).second)
        assertEquals("Not enough free space.", text(ready.copy(problem = UpdateProblem.Space)).second)
    }

    @Test fun `the Library speaks of an update only when there is something to do`() {
        assertNull(UpdateText.alert(null))
        assertNull(UpdateText.alert(UpdateUi(checkedAt = now)))
        assertNull(UpdateText.alert(UpdateUi(release = release, phase = UpdatePhase.Downloading(0))))
        assertEquals("Update available", UpdateText.alert(UpdateUi(release = release)))
        assertEquals("Update ready to install", UpdateText.alert(UpdateUi(release = release, phase = UpdatePhase.Ready)))
    }
}
