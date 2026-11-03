package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.pack.LibraryState
import nz.bushline.app.pack.MapSource
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.tracking.LiveCompass
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.UserLayer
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
    /** The verified tile release the map draws, or null when this phone has none. */
    val release: VerifiedRelease? = null,
    /** DOC tracks, huts and campsites, or null until loaded. */
    val doc: DocSnapshot? = null,
    /** The user's own places, routes and layers, plus finished walks read from their journals. */
    val yours: LibraryFile = LibraryFile(),
    val walks: List<RecordingSummary> = emptyList(),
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
    val showSatellites: () -> Unit = {},
    val startFollowing: (SectionDefinition, String) -> Unit = { _, _ -> },
    val pauseFollowing: () -> Unit = {},
    val resumeFollowing: () -> Unit = {},
    val endFollowing: () -> Unit = {},
    val dismissFollowing: () -> Unit = {},
    val openLocationSettings: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    /** Asks the server for the current map release again. */
    val refreshMap: () -> Unit = {},
    val packs: PackActions = PackActions(),
    val yours: YoursActions = YoursActions(),
)

/** Changes to the user's own things. Every call persists before the state flow updates. */
data class YoursActions(
    val savePlace: (SavedPlace, done: (Boolean) -> Unit) -> Unit = { _, done -> done(true) },
    val deletePlace: (String) -> Unit = {},
    /** [done] reports whether the route reached storage, so a draft is only dropped once it is safe. */
    val saveRoute: (SavedRoute, done: (Boolean) -> Unit) -> Unit = { _, done -> done(true) },
    val deleteRoute: (String) -> Unit = {},
    val deleteWalk: (String) -> Unit = {},
    val putLayer: (UserLayer) -> Unit = {},
    val removeLayer: (String) -> Unit = {},
    /** Copies a picked image into app storage and pins it over [corners]; reports a problem as text. */
    val pinImage: (android.net.Uri, String, List<LatLon>, done: (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(true) },
)
