package nz.bushline.app.shell

import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.pack.LibraryState
import nz.bushline.app.pack.MapSource
import nz.bushline.app.tracking.LiveCompass
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.SectionDefinition

/** Sensor, recording and library state the chrome reads. Defaults describe an idle, offline app. */
data class LiveUi(
    val location: LiveLocation = LiveLocation(),
    val compass: LiveCompass = LiveCompass(),
    val recording: RecordingUi? = null,
    val library: LibraryState = LibraryState(),
    /** Boot-elapsed time for freshness; ticks only while something live is shown. */
    val now: ClockReading? = null,
    /** The user refused location and Android will not ask again; only Settings can change it. */
    val locationBlocked: Boolean = false,
    val notificationsAllowed: Boolean = true,
    val imagery: ImageryState = ImageryState.NotIncluded,
) {
    fun ageSeconds(fix: PositionFix): Long? = now?.takeIf { it.bootId == fix.time.bootId }
        ?.let { ((it.elapsedNanos - fix.time.elapsedNanos) / 1_000_000_000L).coerceAtLeast(0) }

    /** Fixes older than the reviewed 30 s policy age are shown as stale, never as current. */
    fun isFresh(fix: PositionFix): Boolean = FollowStatusRules.isFresh(fix, now)
}

data class PackActions(
    val checkCatalogue: () -> Unit = {},
    val download: (HostedManifest) -> Unit = {},
    val pause: (String) -> Unit = {},
    val cancel: (String) -> Unit = {},
    val resume: (String) -> Unit = {},
    val discard: (String) -> Unit = {},
    val delete: (String) -> Unit = {},
    val select: (MapSource) -> Unit = {},
)

data class LiveActions(
    val locate: () -> Unit = {},
    val toggleCompass: () -> Unit = {},
    val showSatellites: () -> Unit = {},
    val startFollowing: (SectionDefinition, String) -> Unit = { _, _ -> },
    val pauseFollowing: () -> Unit = {},
    val resumeFollowing: () -> Unit = {},
    val endFollowing: () -> Unit = {},
    val dismissFollowing: () -> Unit = {},
    val openLocationSettings: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val packs: PackActions = PackActions(),
)
