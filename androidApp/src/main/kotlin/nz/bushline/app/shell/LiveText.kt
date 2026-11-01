package nz.bushline.app.shell

import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.app.tracking.OrientationState
import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.FixRejection
import nz.bushline.shared.tracking.HeadingAccuracy
import nz.bushline.shared.tracking.SessionState
import kotlin.math.roundToInt

/** A compact readout: short [value] for the bezel, full [description] for speech and the panels. */
data class Readout(val value: String, val description: String, val alert: Boolean = false)

/** One place that turns live state into words, so chip, panels and notification agree. */
object LiveText {
    fun position(live: LiveUi): Readout {
        val loc = live.location
        val fix = loc.fix
        return when {
            loc.clockUnavailable -> Readout("n/a", "Location unavailable: this device does not report a boot identity", true)
            !loc.wanted && fix == null -> Readout("off", "Location is off")
            loc.access == LocationAccess.NONE -> Readout("off", if (live.locationBlocked) "Location permission denied. Change it in Settings." else "Location permission needed", true)
            loc.access == LocationAccess.APPROXIMATE -> Readout("approx", "Only approximate location is allowed. Precise location is needed for GNSS" +
                if (live.locationBlocked) "; change it in Settings." else ".", true)
            loc.source == LocationSourceState.PROVIDER_DISABLED -> Readout("off", "Location is turned off in system settings", true)
            loc.source == LocationSourceState.HARDWARE_UNAVAILABLE -> Readout("n/a", "This device has no GNSS receiver", true)
            loc.source == LocationSourceState.ERROR -> Readout("error", "Location stopped because of an error", true)
            fix == null -> Readout("…", rejectionNote(loc.rejection) ?: "Searching for a GNSS fix")
            !live.isFresh(fix) -> Readout("old", "Last fix ${age(live, fix)} old. Waiting for a new one.", true)
            else -> {
                val acc = fix.horizontalAccuracyMetres
                Readout(acc?.let { "±${it.roundToInt()} m" } ?: "±?",
                    "GNSS fix " + (acc?.let { "within about ${it.roundToInt()} metres (68% confidence)" } ?: "with unknown accuracy"))
            }
        }
    }

    fun chipLabel(live: LiveUi) = if (live.recording?.state == SessionState.ACTIVE) "REC" else "GNSS"

    fun rejectionNote(r: FixRejection?): String? = when (r) {
        FixRejection.MOCK -> "Ignoring positions from a mock location app"
        FixRejection.STALE -> "Ignoring an old position"
        FixRejection.OTHER_BOOT, FixRejection.FUTURE -> "Ignoring a position with an inconsistent time"
        FixRejection.INVALID -> "Ignoring an invalid position"
        FixRejection.POOR_ACCURACY -> "Position accuracy is poor"
        FixRejection.MISSING_ACCURACY -> "Position accuracy unknown"
        FixRejection.OUT_OF_ORDER, null -> null
    }

    fun age(live: LiveUi, fix: nz.bushline.shared.tracking.PositionFix): String =
        live.ageSeconds(fix)?.let { s -> if (s < 90) "$s s" else "${s / 60} min" } ?: "unknown"

    /** The compass is magnetic and separate from the map's rotation; null when it should not be shown. */
    fun compass(live: LiveUi, wanted: Boolean): Readout? {
        if (!wanted) return null
        val c = live.compass
        val r = c.reading
        return when {
            c.state == OrientationState.UNAVAILABLE -> Readout("—", "No compass sensor on this device", true)
            c.state == OrientationState.ERROR -> Readout("—", "Compass stopped because of an error", true)
            r == null -> Readout("…", "Compass starting")
            r.accuracy == HeadingAccuracy.UNRELIABLE -> Readout("${Units.degrees(r.magneticHeadingDegrees)}M?",
                "Compass ${Units.degrees(r.magneticHeadingDegrees)} magnetic, unreliable. Move away from metal and wave the phone in a figure eight.", true)
            else -> {
                val err = r.estimatedHeadingErrorDegrees?.let { ", within about ${it.roundToInt()}°" } ?: ""
                Readout("${Units.degrees(r.magneticHeadingDegrees)}M",
                    "Compass ${Units.degrees(r.magneticHeadingDegrees)} magnetic, accuracy ${r.accuracy.name.lowercase()}$err")
            }
        }
    }
}
