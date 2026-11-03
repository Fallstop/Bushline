package nz.bushline.app.shell

import nz.bushline.app.tracking.LocationAccess

/**
 * Judges from each permission result whether Android will still show its location dialog. Android
 * reports no rationale both when it has stopped asking and when its dialog was merely dismissed, so a
 * single quiet refusal from nothing is not taken as final.
 */
class Refusals {
    private var deniedOnce = false
    private var quiet = 0

    /** True when only Settings can grant location now. [rationale] is read after the result. */
    fun blocked(askedFrom: LocationAccess, access: LocationAccess, rationale: Boolean): Boolean = when {
        access == LocationAccess.PRECISE -> { deniedOnce = false; quiet = 0; false }
        rationale -> { deniedOnce = true; quiet = 0; false }
        // Granting approximate from nothing reports no rationale, yet Android still offers the upgrade.
        askedFrom == LocationAccess.NONE && access == LocationAccess.APPROXIMATE -> { quiet = 0; false }
        // Keeping approximate fixes the refusal at once (USER_FIXED), but a dismissed upgrade dialog does not.
        askedFrom == LocationAccess.APPROXIMATE -> { quiet++; quiet >= 2 }
        else -> { quiet++; deniedOnce || quiet >= 2 }
    }

    /** After Settings, Android may ask again or not; one more quiet refusal is then enough to say so. */
    fun backFromSettings() { deniedOnce = true; quiet = 0 }
}

object FirstRun {
    /**
     * Whether this install has had its welcome. Installs from before the welcome existed have a saved
     * camera and count as welcomed; a new one is not until the page is left, even if Bushline is closed first.
     */
    fun welcomed(stored: Boolean?, hasSavedCamera: Boolean): Boolean = stored ?: hasSavedCamera
}
