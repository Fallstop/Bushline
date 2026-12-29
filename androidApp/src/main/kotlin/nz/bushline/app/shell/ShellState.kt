package nz.bushline.app.shell

import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.SessionState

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
    val bounds: BoundingBox? = null,
    /** Unpadded centre for map restoration and layer previews. The instruments and nearby results use [target]. */
    val screenCentre: LatLon = target,
)

/** A route being drawn. Measuring is the same thing, just not kept unless the user asks. */
data class PlanDraft(
    val routeId: String? = null,
    val name: String = "",
    val points: List<LatLon> = emptyList(),
    val follow: Boolean = true,
    val measuring: Boolean = false,
    /** Saved shapes keep their original order even on loops with identical endpoints. */
    val kept: OriginalLegs? = null,
    val keptFollow: Boolean = follow,
    /** Sticky exceptions to the route setting, keyed by the leg's start index. */
    val legModes: Map<Int, Boolean> = emptyMap(),
    /** Reverse the original shapes too, even on a loop whose waypoint list is a palindrome. */
    val reversed: Boolean = false,
    /** For an unsaved plan begun from a DOC line, the stored national data supplies its vertices. */
    val sourceTrack: String? = null,
    val baseUpdated: Long? = null,
    /** The saved route as this drawing found it, or null for one begun anew. */
    val opened: PlanDraft? = null,
    val pointNames: Map<Int, String> = emptyMap(),
    val editing: PointEdit? = null,
    /** The point whose name is being typed, below 0 for the plan's own. It stays with its point when another goes in before it. */
    val naming: Int? = null,
    /** The only point is where the plan ends, so the next one goes before it. Never set with two points or more. */
    val arriving: Boolean = false,
    /** The pages this drawing took the place of, lowest first. Closing it opens them again. */
    val begunFrom: List<Route> = emptyList(),
    /** Endpoints fitted while routing. A completed first leg can refine only this particular camera request. */
    val initialFit: MapCommand.Frame? = null,
    val undo: List<PlanChange> = emptyList(),
    val redo: List<PlanChange> = emptyList(),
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
    data object ExportGpx : Route
    data class Yours(val kind: YourKind) : Route
    data object YourLayers : Route
    data object Layers : Route
    data object MapKey : Route
    data object AddLayer : Route
    data object Offline : Route
    /** Choosing an area to download; the frame over the map is the selection. */
    data object NewArea : Route
    data class Area(val id: String) : Route
    data object Position : Route
    data object About : Route
    data object Plan : Route
    /** Read the profile and pan freely without appending more points. */
    data object PlanProfile : Route
    data object FindPoint : Route
    data class Lookup(val query: String) : Route
    data class SharedDoc(val link: GeoLink.Doc) : Route
    /** Both modes reserve gestures for lining up a picture. */
    sealed interface Align : Route {
        class New(val uri: String) : Align {
            val preview = androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
            val failed = androidx.compose.runtime.mutableStateOf(false)
        }
        class Edit(val fit: ImageAdjustment) : Align
    }
    data class Hut(val id: String) : Route
    data class Track(val id: String) : Route
    /** A walk from DOC's guide (`doc-walk:<guid>`): DOC's description of it, from its start. */
    data class DocWalk(val id: String) : Route
    /** Getting ready to follow a DOC track, saved route or recording: which way, and optionally which piece or stretch; the choice is [ShellState.draft]. */
    data class Follow(val trackId: String) : Route
    data class Pin(val at: LatLon, val place: nz.bushline.shared.search.NamedPlace? = null, val label: String? = null) : Route
    data class Place(val id: String) : Route
    data class EditPlace(val id: String) : Route
    data class SavedRoute(val id: String) : Route
    data class Recording(val id: String) : Route
    /** Previewing a GPX file before it joins Yours; [id] is its session in GpxInbox. */
    data class ImportGpx(val id: String) : Route

    /** Something on the map; opening another one replaces it rather than piling up. */
    val isThing get() = this is Hut || this is Track || this is DocWalk || this is SharedDoc || this is Pin || this is Place || this is SavedRoute || this is Recording
}

data class ShellState(
    val stack: List<Route> = listOf(Route.Home),
    val detent: Detent = Detent.Peek,
    val basemap: Basemap = Basemap.Topo,
    val overlays: Overlays = Overlays(),
    val camera: CameraReadout? = null,
    /** The user asked to see their position on the map (foreground only). */
    val locate: Boolean = false,
    /** A pan releases the camera without changing location access or the recording. */
    val keepCentred: Boolean = false,
    /** The map turns with the phone. The compass itself is always on while the app is visible. */
    val headingUp: Boolean = false,
    val draft: SectionDraft? = null,
    val plan: PlanDraft? = null,
    /** A recording, measurement or very early edit can be in front of a recovered plan. */
    val interrupted: PlanDraft? = null,
    val confirm: Confirm? = null,
    val query: String = "",
    val list: ListView = ListView(),
    /** Home's search field should take focus once; set by "Find a place" on the welcome page. */
    val focusSearch: Boolean = false,
    /** Opening the sheet and keyboard moves the padded camera target. Rank from the view before typing. */
    val searchCentre: LatLon? = null,
    val topoDetail: nz.bushline.app.topo.TopoDetail = nz.bushline.app.topo.TopoDetail.Normal,
) {
    val route: Route get() = stack.last()

    /** The thing the stack is about, even with a tool page such as Layers opened over it. */
    private val thing: Route? get() = stack.lastOrNull { it.isThing || it is Route.Follow }
    val selectedTrackId: String? get() = when (val r = thing) { is Route.Track -> r.id; is Route.Follow -> r.trackId.takeIf { draft?.saved == null }; else -> null }
    val selectedWalkId: String? get() = (thing as? Route.DocWalk)?.id
    val selectedPlaceId: String? get() = (thing as? Route.Place)?.id
    val selectedHutId: String? get() = (thing as? Route.Hut)?.id
    val pin: LatLon? get() = (thing as? Route.Pin)?.at
    val planning: Boolean get() = plan != null && Route.Plan in stack

    val checkpoint: PlanDraft? get() = interrupted ?: plan?.takeIf { planning && !it.measuring && it.points.isNotEmpty() }

    /** A link or GPX preview keeps its own camera and page, with the old draft under it. If a
     * different drawing already started, keep the old checkpoint until the user chooses between them. */
    fun recoverPlan(drawing: PlanDraft, recording: Boolean): ShellState = when {
        planning && sameDraft(plan, drawing) -> this
        recording || planning -> copy(interrupted = drawing)
        route == Route.Home -> startPlan(drawing)
        else -> copy(stack = listOf(Route.Home, Route.Plan) + stack.drop(1), plan = drawing)
    }

    fun recordingHome(): ShellState = home().copy(interrupted = checkpoint?.copy(editing = null, naming = null))

    /**
     * What this screen does when a recording goes [from] one state [to] another, whichever button did it: here, in
     * the notification or on a watch. Carrying on centres the map again, but never under a line being drawn.
     */
    fun recordingTurned(from: SessionState?, to: SessionState?): ShellState = when (to) {
        SessionState.ACTIVE -> if (from == SessionState.PAUSED && !planning) copy(keepCentred = true) else this
        SessionState.PAUSED -> this
        else -> if (confirm == Confirm.EndRecording) copy(confirm = null) else this
    }

    fun resumeInterrupted(): ShellState {
        val drawing = interrupted ?: return this
        return copy(interrupted = null, plan = drawing, confirm = null,
            stack = if (planning) stack else listOf(Route.Home, Route.Plan) + stack.drop(1))
    }

    /** A link in a detail page can return to the trip. Tapping features on the map still replaces the selection. */
    fun open(r: Route, at: Detent = defaultDetent(r), linked: Boolean = false): ShellState {
        val existing = stack.indexOf(r)
        val next = when {
            existing >= 0 && r != Route.Home && Route.Plan in stack.drop(existing + 1) -> stack - r + r
            existing >= 0 -> stack.take(existing + 1)
            !linked && r.isThing && route.isThing -> stack.dropLast(1) + r
            else -> stack + r
        }
        return copy(stack = next, detent = at, confirm = null, draft = draft.takeIf { next.any { it is Route.Follow } },
            plan = plan.takeIf { Route.Plan in next })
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
        if (stack.size == 1) return if (detent != Detent.Peek || query.isNotEmpty()) copy(detent = Detent.Peek, query = "", searchCentre = null) else this
        val from = if (route == Route.Plan) plan?.begunFrom.orEmpty() else emptyList()
        val next = stack.dropLast(1) - from.toSet() + from
        val height = if (next.last() == Route.Home && query.isNotBlank()) Detent.Full else defaultDetent(next.last())
        val previous = copy(stack = next, detent = height, confirm = null,
            draft = draft.takeIf { next.any { it is Route.Follow } }, plan = plan.takeIf { Route.Plan in next })
        return if (route == Route.Plan && interrupted != null) previous.resumeInterrupted() else previous
    }

    /** Back from a plan with something to lose asks first, like its Close button; a second Back cancels the question. */
    fun backOrConfirm(): ShellState = when {
        confirm != null -> copy(confirm = null)
        route == Route.Plan && plan?.editing != null -> copy(plan = plan.copy(editing = null))
        route == Route.Plan && plan?.let { !it.measuring && it.points.size >= 2 && it.hasChanges } == true -> copy(confirm = Confirm.DiscardPlan)
        else -> back()
    }

    fun home() = copy(stack = listOf(Route.Home), detent = Detent.Peek, confirm = null, draft = null, plan = null,
        query = "", searchCentre = null)

    /** Opens a Library list with a fresh search; the chosen order stays. */
    fun showYours(kind: YourKind) = copy(list = list.copy(query = "")).open(Route.Yours(kind))

    fun selectTrack(id: String) = open(Route.Track(id))
    fun selectHut(id: String) = open(Route.Hut(id))
    /** Only one preview owns the draft, even if a different line was opened from the map. */
    fun follow(trackId: String, draft: SectionDraft = SectionDraft(trackId)) =
        copy(stack = stack.filterNot { it is Route.Follow }, draft = draft).open(Route.Follow(trackId))

    /** Starts drawing; a plan replaces whatever thing was open so the map is free to tap on, until it is closed. */
    fun startPlan(p: PlanDraft): ShellState {
        if (planning) return open(Route.Plan)
        val next = stack.filterNot { (it.isThing && !(it is Route.SavedRoute && it.id == p.routeId)) || it == Route.Plan } + Route.Plan
        val from = stack.takeLastWhile { it.isThing && it !in next }
        return copy(stack = next, plan = p.copy(begunFrom = from), detent = Detent.Peek, confirm = null, draft = draft.takeIf { next.any { it is Route.Follow } })
    }

    fun cycleDetent() = copy(detent = when (detent) { Detent.Peek -> Detent.Half; Detent.Half -> Detent.Full; Detent.Full -> Detent.Peek })

    fun toggleHeadingUp() = copy(headingUp = !headingUp)

    companion object {
        fun defaultDetent(r: Route) = when {
            r == Route.Home || r == Route.Welcome || r == Route.Plan || r == Route.NewArea || r is Route.Align || r.isThing -> Detent.Peek
            r == Route.FindPoint || r is Route.Lookup || r is Route.EditPlace -> Detent.Full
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
    /** With [unlessShown], only when one of those points is out of sight. */
    data class Frame(val west: Double, val south: Double, val east: Double, val north: Double, val animate: Boolean = true,
                     val download: Boolean = false, val unlessShown: List<LatLon> = emptyList()) : MapCommand
    data class Refine(val initial: Frame, val resolved: Frame) : MapCommand
}

internal fun BoundingBox.frame(unlessShown: List<LatLon> = emptyList()) =
    MapCommand.Frame(west, south, east, north, unlessShown = unlessShown)

/** Keep a chosen zoom while walking and avoid animating a few pixels of GPS noise. */
internal fun positionTarget(camera: CameraReadout?, point: LatLon, acquired: Boolean): MapCommand.CenterOn? {
    if (acquired && camera != null) {
        val threshold = maxOf(3.0, camera.metersPerPixel * 6)
        if (nz.bushline.shared.geo.Geodesy.distance(camera.target, point) < threshold) return null
    }
    return MapCommand.CenterOn(point.lat, point.lon, minZoom = if (acquired) 0.0 else 14.0)
}
