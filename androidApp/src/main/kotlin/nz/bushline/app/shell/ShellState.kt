package nz.bushline.app.shell

import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg

/** Sheet heights: Peek is a one-glance summary, Half adds details, Full is for reading. */
enum class Detent { Peek, Half, Full }

enum class Basemap(val label: String) { Topo("Topo"), Vector("OSM"), Aerial("Aerial") }

/** [docTracks] is the choice made on the Layers page, kept for every basemap; null until one is made. */
data class Overlays(val docTracks: Boolean? = null, val huts: Boolean = true, val campsites: Boolean = true, val hillshade: Boolean = true) {
    /**
     * DOC's lines on [basemap]. Unchosen, they are off on Topo, which prints 92% of DOC's track length as
     * its own lines, and on elsewhere: photos have no lines underneath, and OSM's paths were not measured.
     */
    fun docTracksOn(basemap: Basemap): Boolean = docTracks ?: (basemap != Basemap.Topo)
}

/** The three kinds of thing the user makes; each has its own list in the Library. */
enum class YourKind(val label: String, val one: String) { Routes("Routes", "route"), Places("Places", "place"), Walks("Walks", "walk") }

/** What a location request is for, so the question can say why in the user's own terms. */
enum class LocationWhy { Position, Satellites, Record }

enum class ListSort(val label: String) { Recent("Recent"), Nearby("Nearby") }

/** Search and order of the Library lists, kept here so they survive opening an item and coming back. */
data class ListView(val query: String = "", val sort: ListSort = ListSort.Recent)

/** What the map camera reports; metersPerPixel is per physical pixel at the camera target, [bounds] what is on screen. */
data class CameraReadout(
    val target: LatLon, val zoom: Double, val bearing: Double, val metersPerPixel: Double,
    val bounds: nz.bushline.shared.geo.BoundingBox? = null,
)

/** A route being drawn. Measuring is the same thing, just not kept unless the user asks. */
data class PlanDraft(
    val routeId: String? = null,
    val name: String = "",
    val points: List<LatLon> = emptyList(),
    val follow: Boolean = true,
    val measuring: Boolean = false,
    /** Legs of the route being edited, by their two waypoints; reused while those points and [follow] are unchanged. */
    val kept: Map<Pair<LatLon, LatLon>, Leg> = emptyMap(),
    val keptFollow: Boolean = follow,
    /** Tells one drawing session from another, so a late save result only touches its own plan. */
    val session: Long = nextSession(),
) {
    companion object { private var counter = 0L; @Synchronized fun nextSession() = ++counter }
}

/**
 * A page in the sheet. The sheet is a back stack over the map: things and tools are pushed onto it,
 * so new features become new pages instead of new tabs.
 */
sealed interface Route {
    data object Home : Route
    /** First launch only: what Bushline is for, what works without signal, and where to start. */
    data object Welcome : Route
    /** Why Bushline wants location, shown before Android's own dialog; [why] is what the user tried to do. */
    data class LocationAsk(val why: LocationWhy) : Route
    /** Everything the user owns, then the quieter utilities. */
    data object Library : Route
    data class Yours(val kind: YourKind) : Route
    data object YourLayers : Route
    data object Layers : Route
    data object AddLayer : Route
    data object Offline : Route
    /** Choosing an area to download; the frame over the map is the selection. */
    data object NewArea : Route
    data class Area(val id: String) : Route
    data object Position : Route
    data object About : Route
    data object Plan : Route
    /** Lining the map up under a picked image before pinning it; [uri] is the picked content. */
    data class Align(val uri: String) : Route
    data class Hut(val id: String) : Route
    data class Track(val id: String) : Route
    /** A walk from DOC's guide (`doc-walk:<guid>`): DOC's description of it, from its start. */
    data class DocWalk(val id: String) : Route
    /** Getting ready to follow a DOC track: which way, and optionally which piece or stretch; the choice is [ShellState.draft]. */
    data class Follow(val trackId: String) : Route
    data class Pin(val at: LatLon) : Route
    data class Place(val id: String) : Route
    data class SavedRoute(val id: String) : Route
    data class Recording(val id: String) : Route
    /** Previewing a GPX file before it joins Yours; [id] is its session in GpxInbox. */
    data class ImportGpx(val id: String) : Route

    /** Something on the map; opening another one replaces it rather than piling up. */
    val isThing get() = this is Hut || this is Track || this is DocWalk || this is Pin || this is Place || this is SavedRoute || this is Recording
}

data class ShellState(
    val stack: List<Route> = listOf(Route.Home),
    val detent: Detent = Detent.Peek,
    val basemap: Basemap = Basemap.Topo,
    val overlays: Overlays = Overlays(),
    val camera: CameraReadout? = null,
    /** The user asked to see their position on the map (foreground only). */
    val locate: Boolean = false,
    /** The map turns with the phone. The compass itself is always on while the app is visible. */
    val headingUp: Boolean = false,
    val draft: SectionDraft? = null,
    val plan: PlanDraft? = null,
    val confirm: Confirm? = null,
    val query: String = "",
    val list: ListView = ListView(),
    /** Home's search field should take focus once; set by "Find a place" on the welcome page. */
    val focusSearch: Boolean = false,
) {
    val route: Route get() = stack.last()

    /** The thing the stack is about, even with a tool page such as Layers opened over it. */
    private val thing: Route? get() = stack.lastOrNull { it.isThing || it is Route.Follow }
    val selectedTrackId: String? get() = when (val r = thing) { is Route.Track -> r.id; is Route.Follow -> r.trackId; else -> null }
    val selectedHutId: String? get() = (thing as? Route.Hut)?.id
    val pin: LatLon? get() = (thing as? Route.Pin)?.at
    val planning: Boolean get() = plan != null && Route.Plan in stack

    fun open(r: Route, at: Detent = defaultDetent(r)): ShellState {
        val existing = stack.indexOf(r)
        val next = when {
            existing >= 0 -> stack.take(existing + 1)
            r.isThing && route.isThing -> stack.dropLast(1) + r
            else -> stack + r
        }
        return copy(stack = next, detent = at, confirm = null, draft = draft.takeIf { next.any { it is Route.Follow } })
    }

    /**
     * A tool button opens its page, or closes it (and anything opened from it) when it is already open.
     * A plan drawn on top of it is never closed this way: the page is brought forward over the plan instead.
     */
    fun toggle(r: Route): ShellState {
        val at = stack.indexOf(r)
        return when {
            at < 0 -> open(r)
            Route.Plan in stack.drop(at + 1) -> copy(stack = stack - r + r, detent = defaultDetent(r), confirm = null)
            else -> copy(stack = stack.take(at + 1)).back()
        }
    }

    fun back(): ShellState {
        if (stack.size == 1) return if (detent != Detent.Peek || query.isNotEmpty()) copy(detent = Detent.Peek, query = "") else this
        val next = stack.dropLast(1)
        return copy(stack = next, detent = defaultDetent(next.last()), confirm = null,
            draft = draft.takeIf { next.any { it is Route.Follow } }, plan = plan.takeIf { Route.Plan in next })
    }

    /** Back from a plan worth keeping asks first, like its Close button; a second Back cancels the question. */
    fun backOrConfirm(): ShellState = when {
        confirm != null -> copy(confirm = null)
        route == Route.Plan && plan?.let { !it.measuring && it.points.size >= 2 } == true -> copy(confirm = Confirm.DiscardPlan)
        else -> back()
    }

    fun home() = copy(stack = listOf(Route.Home), detent = Detent.Peek, confirm = null, draft = null, plan = null)

    /** Opens a Library list with a fresh search; the chosen order stays. */
    fun showYours(kind: YourKind) = copy(list = list.copy(query = "")).open(Route.Yours(kind))

    fun selectTrack(id: String) = open(Route.Track(id))
    fun selectHut(id: String) = open(Route.Hut(id))
    /** Opens the Follow page for a DOC track with [draft] as its starting choice (see [FollowDefaults]). */
    fun follow(trackId: String, draft: SectionDraft = SectionDraft(trackId)) = copy(draft = draft).open(Route.Follow(trackId))

    /** Starts drawing; a plan replaces whatever thing was open so the map is free to tap on. */
    fun startPlan(p: PlanDraft): ShellState {
        val next = stack.filterNot { it.isThing || it == Route.Plan } + Route.Plan
        return copy(stack = next, plan = p, detent = Detent.Peek, confirm = null, draft = draft.takeIf { next.any { it is Route.Follow } })
    }

    fun cycleDetent() = copy(detent = when (detent) { Detent.Peek -> Detent.Half; Detent.Half -> Detent.Full; Detent.Full -> Detent.Peek })

    fun toggleHeadingUp() = copy(headingUp = !headingUp)

    companion object {
        fun defaultDetent(r: Route) = when {
            r == Route.Home || r == Route.Plan || r == Route.NewArea || r.isThing -> Detent.Peek
            r == Route.Welcome -> Detent.Full
            else -> Detent.Half
        }
    }
}

/** Inline confirmations shown in the sheet, so the map stays visible behind them. */
sealed interface Confirm {
    data class DeletePack(val packId: String) : Confirm
    data class Download(val packId: String, val revision: String) : Confirm
    data object EndRecording : Confirm
    data object DiscardPlan : Confirm
    data class Delete(val what: Route) : Confirm
}

sealed interface MapCommand {
    data class CenterOn(val lat: Double, val lon: Double, val minZoom: Double = 14.0) : MapCommand
    data class ZoomBy(val delta: Double) : MapCommand
    data object ResetNorth : MapCommand
    /** Turns the map without animation; used many times a second in heading-up mode. */
    data class Rotate(val bearing: Double) : MapCommand
    data class Frame(val west: Double, val south: Double, val east: Double, val north: Double, val animate: Boolean = true) : MapCommand
}
