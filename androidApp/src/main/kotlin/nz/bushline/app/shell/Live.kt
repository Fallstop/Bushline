package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.tracking.LiveCompass
import nz.bushline.app.tracking.LiveLocation
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.app.library.RouteSave
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.UserLayer
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.SectionDefinition

/** A failed load is distinct from a route that has not been opened yet. */
class OpenRoute(val entry: SavedRoute, val full: SavedRoute?)
class OpenWalk(val entry: RecordingSummary, val full: RecordingSummary?)

/** Sensor, recording and library state the chrome reads. Defaults describe an idle, offline app. */
data class LiveUi(
    val location: LiveLocation = LiveLocation(),
    val compass: LiveCompass = LiveCompass(),
    val recording: RecordingUi? = null,
    /** Boot-elapsed time for freshness; ticks only while something live is shown. */
    val now: ClockReading? = null,
    /** The user refused location and Android will not ask again; only Settings can change it. */
    val locationBlocked: Boolean = false,
    val notificationsAllowed: Boolean = true,
    /** The verified tile release the map draws, or null when this phone has none. */
    val release: VerifiedRelease? = null,
    /** The vector Topo packs the map has, for credits; empty until one is known. */
    val topo: List<nz.bushline.app.map.TopoEdition> = emptyList(),
    /** DOC tracks, huts and campsites, or null until loaded. */
    val doc: DocSnapshot? = null,
    /** What DOC says about its huts, campsites and walks, or null until loaded or when the phone has none. */
    val guide: nz.bushline.app.doc.DocGuide? = null,
    /** The user's own places, routes and layers, plus finished walks read from their journals. */
    val yours: LibraryFile = LibraryFile(),
    val walks: List<RecordingSummary> = emptyList(),
    val net: nz.bushline.app.tileapi.NetStatus = nz.bushline.app.tileapi.NetStatus(),
    /** False in builds with no map server, where only maps already on the phone can draw. */
    val hasServer: Boolean = true,
    val places: nz.bushline.app.search.PlaceCatalog? = null,
    val loadingPlaces: Boolean = false,
    val opened: OpenRoute? = null,
    val openedWalk: OpenWalk? = null,
    val libraryProblem: String? = null,
    /** The Pebble app does not let Bushline speak to the watch, because the user has not allowed it there. */
    val pebbleRefuses: Boolean = false,
    /** A Bushline watch app has spoken to this phone, and may be spoken to. */
    val watch: Boolean = false,
    /** The persisted release check finished with only the built-in country map. */
    val overviewOnly: Boolean = false,
) {
    fun fullWalk(entry: RecordingSummary): RecordingSummary? =
        if (entry.index == null) entry else openedWalk?.takeIf { it.entry == entry }?.full

    fun fullRoute(entry: SavedRoute): SavedRoute? =
        if (entry.archive == null) entry else opened?.takeIf { it.entry == entry }?.full

    fun ageSeconds(fix: PositionFix): Long? = now?.takeIf { it.bootId == fix.time.bootId }
        ?.let { ((it.elapsedNanos - fix.time.elapsedNanos) / 1_000_000_000L).coerceAtLeast(0) }

    /** Fixes older than the reviewed 30 s policy age are shown as stale, never as current. */
    fun isFresh(fix: PositionFix): Boolean = FollowStatusRules.isFresh(fix, now)
}

data class LiveActions(
    val locate: () -> Unit = {},
    /** Asks for location again for whatever needed it, after the user has read why (see [Route.LocationAsk]). */
    val allowLocation: () -> Unit = {},
    /** The user chose not to share location now; drops the request that was waiting for it. */
    val declineLocation: () -> Unit = {},
    /** Asks for the access the map needs to show your position, from the status line. */
    val requestPosition: () -> Unit = {},
    val openInternetSettings: () -> Unit = {},
    val showSatellites: () -> Unit = {},
    val startFollowing: (SectionDefinition, String, LatLon) -> Unit = { _, _, _ -> },
    /** Records a walk with no route, after the location question if it is needed. */
    val recordWalk: () -> Unit = {},
    val reanchor: (String) -> Unit = {},
    val pauseFollowing: () -> Unit = {},
    val resumeFollowing: () -> Unit = {},
    val endFollowing: () -> Unit = {},
    val dismissFollowing: () -> Unit = {},
    val openLocationSettings: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val refreshMap: () -> Unit = {},
    val showOnWatch: (nz.bushline.app.watch.WatchShow.Wish) -> Unit = {},
    val yours: YoursActions = YoursActions(),
)

/** Changes to the user's own things. Every call persists before the state flow updates. */
data class YoursActions(
    val savePlace: (SavedPlace, done: (Boolean) -> Unit) -> Unit = { _, done -> done(true) },
    val deletePlace: (String) -> Unit = {},
    /** [done] reports whether the route reached storage, so a draft is only dropped once it is safe. */
    val saveRoute: (SavedRoute, Long?, done: (RouteSave) -> Unit) -> Unit = { _, _, done -> done(RouteSave.SAVED) },
    val deleteRoute: (String) -> Unit = {},
    val deleteWalk: (String) -> Unit = {},
    val renameWalk: (String, String) -> Unit = { _, _ -> },
    val putLayer: (UserLayer) -> Unit = {},
    val alignImage: (UserLayer, List<LatLon>, done: (Boolean) -> Unit) -> Unit = { _, _, done -> done(true) },
    val removeLayer: (String) -> Unit = {},
    /** Copies a picked image into app storage and pins it over [corners]; reports a problem as text. */
    val pinImage: (android.net.Uri, String, List<LatLon>, done: (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(true) },
)
