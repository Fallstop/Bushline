package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import nz.bushline.app.elevation.ProfileState
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.RunKind
import nz.bushline.shared.route.WalkingTime
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.shell.FollowDefaults
import nz.bushline.app.shell.track
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.share.rememberGpxShare
import nz.bushline.app.theme.Icons
import nz.bushline.app.tracking.SavedLine
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.app.watch.WatchShow
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.SessionState

/**
 * A route of yours: how far, how long and how much up and down first, then what to do with it. Renaming
 * and deleting are rare, so they wait in the "⋯" menu.
 */
@Composable
fun ColumnScope.SavedRoutePage(id: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val entry = live.yours.routes.firstOrNull { it.id == id } ?: return Header("Route removed", null, nav)
    val r = live.fullRoute(entry)
    if (r == null) {
        val failed = live.opened?.entry == entry
        Header(entry.name, if (failed) "Couldn't read the route file. Nothing was changed." else "Opening route…", nav)
        if (failed) DeleteRow("route", state.confirm == Confirm.Delete(Route.SavedRoute(id)),
            ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.SavedRoute(id))) } },
            cancel = { actions.update { it.copy(confirm = null) } },
            delete = { actions.live.yours.deleteRoute(id); actions.update { it.copy(confirm = null).back() } })
        return
    }
    val export = rememberGpxShare()
    val scope = rememberCoroutineScope()
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    val offline = offlineAreas()
    val parts = remember(r.legs) { routeParts(r) }
    val profile = rememberProfile(parts, routeSource(r))
    val guideWalk = r.guideId?.let { live.guide?.ref(it) }
    val originalWalk = remember(r.legs) { r.legs.indices.all { i ->
        r.legs[i].mode == LegMode.IMPORTED || RoutePlanner.isGap(r.legs, i)
    } }
    var renaming by rememberSaveable(id) { mutableStateOf(false) }
    val confirming = state.confirm == Confirm.Delete(Route.SavedRoute(id))
    PeekArea {
        if (renaming) RenameField(r.name) { name ->
            name?.let { actions.live.yours.saveRoute(entry.copy(name = it, updatedMillis = maxOf(entry.updatedMillis + 1, System.currentTimeMillis())), entry.updatedMillis) {} }
            renaming = false
        } else Header(r.name, null, nav, kicker = guideWalk?.time?.takeIf { originalWalk }?.let { "DOC walk · $it" })
        // The numbers take the full width of the page, as the buttons under them do; past a back control four would not fit.
        Readings(routeReadings(r, profile.state.value), ReadingsKind.Line)
        r.guideId?.let { id -> live.guide?.let { GuideAlertsFor(it, id, null, compact = actions) } }
        remember(r.legs) { LegText.warning(r.legs) }?.let { Trackless(it) }
        ActionRow {
            SavedFollowButton(state, actions, live, busy) { near ->
                SavedLine.route(r, near)
            }
            ActionButton("Edit", Icons.Edit, onClick = {
                // A route drawn with following off must not be re-snapped just by opening it for editing.
                actions.update { it.startPlan(PlanMath.editDraft(r)) }
            })
            RoundIcon(Icons.Share, "Share ${r.name} as GPX", { export.route(r) })
            RoundIcon(Icons.Frame, "Show the whole route", { r.bounds?.let(actions.frame) })
            MoreMenu(r.name, showOnWatch(live, actions) { WatchShow.Wish.of(r) } + buildList {
                if (offline.configured) add(MenuChoice("Download map", Icons.Download) {
                    r.bounds?.let { scope.launch { openTripMap(r.name, it, offline, actions) { parts } } }
                })
                add(MenuChoice("Rename", Icons.Edit) { renaming = true })
                add(MenuChoice("Delete", Icons.Trash) { actions.update { it.copy(confirm = Confirm.Delete(Route.SavedRoute(id))) } })
            }, plain = false)
        }
        if (confirming) DeleteRow("route", true, ask = {},
            cancel = { actions.update { it.copy(confirm = null) } },
            delete = { actions.live.yours.deleteRoute(id); actions.update { it.copy(confirm = null).back() } })
        if (busy) Note("End the walk you're recording to follow this.")
        else if (parts.size > 1 && r.guideId != null) Note("DOC maps this walk in ${parts.size} pieces. Choose one to follow.")
        else if (parts.size > 1) Note("This route has gaps. Choose which piece to follow when you start.")
    }
    r.guideId?.let { guideId ->
        guideWalk?.let { walk ->
            val source = listOfNotNull("DOC walk", walk.time?.takeUnless { originalWalk }, "View guide").joinToString(" · ")
            ListRow(walk.name, source, null, onClick = {
                actions.update { it.open(Route.DocWalk(guideId), linked = true) }
                showWalk(walk, actions)
            }, leading = { KindMark(nz.bushline.app.shell.DocKind.Walk) }, divider = false)
        }
    }
    TripDownload(r.name, r.bounds, actions) { parts }
    LegText.notes(r.legs, LegText.straightLegs(r.legs), dashed = false).forEach { Note(it) }
    RouteElevation(r, parts, profile, below = { LineStops(parts, doc, actions, live.guide) }) {
        r.legs.forEachIndexed { i, leg ->
            Fact(r.pointNames[i + 1]?.let { "To $it" } ?: "Leg ${i + 1}", LegText.leg(leg) ?: (Units.distance(leg.length) + when (leg.mode) {
                LegMode.FOLLOWS_LINE -> " along ${PlanMath.along(leg.lineIds, doc)}"
                LegMode.IMPORTED -> if (r.guideId == null) " as in the file" else " on the DOC walk"
                LegMode.STRAIGHT -> if (RoutePlanner.isGap(r.legs, i)) " gap, not counted" else " straight across country"
            }))
        }
        if (routeReadings(r, profile.state.value).size == 4) WalkingRule()
        ImportedFacts(r)
    }
}

/** A climb over partial terrain cannot support a whole-route walking estimate. */
fun routeReadings(r: SavedRoute, state: ProfileState) = lineReadings(r.length, r.legs, state)

internal fun lineReadings(length: Double, legs: List<Leg>, state: ProfileState): List<Reading> {
    val distance = reading(Units.distance(length), "distance")
    val p = (state as? ProfileState.Ready)?.profile?.takeIf { it.hasHeights } ?: return listOf(distance)
    // An imported line can be a multi-day DOC itinerary, a GPX recording
    // or a branched network. Its total walking time cannot be inferred.
    val timed = p.complete && length > 0 && legs.none { leg ->
        leg.mode == LegMode.IMPORTED || leg.runs.any { it.closed || it.kind == RunKind.FERRY.code }
    }
    return buildList {
        add(distance)
        if (timed) {
            val time = WalkingTime.label(WalkingTime.hours(length, p.ascentMetres, p.descentMetres))
            add(reading(time, "est. walk", "Walking time, estimated, $time"))
        }
        add(reading("${Units.number(p.ascentMetres)} m", "climb"))
        add(reading("${Units.number(p.descentMetres)} m", "descent"))
    }
}

@Composable
internal fun WalkingRule() = Fact("Walking time",
    "Estimated using the DIN 33466 hiking rule with 4 km an hour, 300 m of climb and 500 m of descent per hour. Excludes breaks and delays.")

@Composable
fun ColumnScope.WalkPage(id: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val entry = live.walks.firstOrNull { it.id == id } ?: return Header("Walk removed", null, nav)
    val w = live.fullWalk(entry)
    if (w == null) {
        val failed = live.openedWalk?.entry == entry
        Header(entry.title, if (failed) "Couldn't read the recorded positions. Nothing was changed." else "Opening walk…", nav)
        if (failed) WalkManagement(entry, state, actions)
        return
    }
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    val bounds = w.bounds
    val export = rememberGpxShare()
    PeekArea {
        Header(w.title, listOf(Formats.day(w.startedMillis), Units.distance(w.distance), Formats.duration(w.endedMillis - w.startedMillis)).joinToString(" · "),
            nav, kicker = "Your walk")
        if (w.fixCount == 0) Note("No positions were recorded. There’s no track to show or export.")
        else ActionRow {
            if (w.distance >= 1.0) SavedFollowButton(state, actions, live, busy) { near -> SavedLine.walk(w, near) }
            val forWatch = live.watch && w.finished && w.distance >= 1.0
            // With its label the row would not fit a phone of 360 dp any more.
            if (forWatch) RoundIcon(Icons.Share, "Share ${w.title} as GPX", { export.walk(w) })
            else ActionButton("Share GPX", Icons.Share, primary = w.distance < 1.0, onClick = { export.walk(w) })
            RoundIcon(Icons.Frame, "Show the whole walk", { bounds?.let(actions.frame) })
            if (forWatch) showOnWatch(live, actions) { WatchShow.Wish.of(w) }.forEach { RoundIcon(it.icon, it.label, it.onClick) }
        }
        if (busy && w.distance >= 1.0) Note("End the walk you're recording to follow this.")
        if (!w.finished && w.fixCount > 0) Note("This recording stopped unexpectedly. The last saved position is where it ends.")
        if (w.runCount == 2) Note("There’s a gap in this walk. The distance skips it.")
        else if (w.runCount > 2) Note("There are ${w.runCount - 1} gaps in this walk. The distance skips them.")
    }
    TripDownload(w.title, bounds, actions) { w.lines }
    ElevationSection(w.lines, SourceKind.GNSS, below = { LineStops(w.lines, doc, actions, live.guide) }) {
        Fact("Started", Formats.time(w.startedMillis))
        Fact("Ended", Formats.time(w.endedMillis))
        Fact("Positions", "${w.fixCount} saved")
    }
    WalkManagement(w, state, actions)
}

@Composable
internal fun SavedFollowButton(state: ShellState, actions: ShellActions, live: LiveUi, busy: Boolean, prepare: (LatLon?) -> SectionDraft?) {
    val scope = rememberCoroutineScope()
    var preparing by remember(state.route) { mutableStateOf(false) }
    var empty by remember(state.route) { mutableStateOf(false) }
    val label = when { preparing -> "Preparing…"; empty -> "No line to follow"; else -> "Follow" }
    ActionButton(label, Icons.Play, primary = true, enabled = !busy && !preparing && !empty, onClick = {
        if (!preparing) {
            preparing = true
            val near = live.location.fix?.takeIf(live::isFresh)?.point
            scope.launch {
                val draft = withContext(Dispatchers.Default) { prepare(near) }
                preparing = false
                empty = draft == null
                if (draft != null) {
                    actions.update { if (it.route == state.route) it.follow(draft.trackId, draft) else it }
                    draft.saved?.bounds?.let(actions.frame)
                }
            }
        }
    })
}

@Composable
private fun ColumnScope.WalkManagement(w: nz.bushline.shared.plan.RecordingSummary, state: ShellState, actions: ShellActions) {
    val id = w.id
    Section("Name")
    NameField(w.title) { actions.live.yours.renameWalk(w.id, it) }
    DeleteRow("walk", state.confirm == Confirm.Delete(Route.Recording(id)),
        ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.Recording(id))) } },
        cancel = { actions.update { it.copy(confirm = null) } },
        delete = { actions.live.yours.deleteWalk(id); actions.update { it.copy(confirm = null).back() } })
}

/** A DOC track is reference: follow it, or use it as the start of your own route. */
@Composable
fun ColumnScope.TrackPage(id: String, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val t = doc?.track(id) ?: return Header("Not in this map's DOC data", null, nav)
    val status = statusWord(t.userStatus)
    val scope = rememberCoroutineScope()
    PeekArea {
        Header(t.name, listOfNotNull(Units.distance(t.lengthMeters), t.category, status).joinToString(" · "), nav, kicker = "DOC track")
        ActionRow {
            ActionButton("Follow", Icons.Play, primary = true, onClick = {
                actions.update { it.follow(t.id, FollowDefaults.draft(t, FollowDefaults.near(live))) }; t.bounds?.let(actions.frame)
            })
            ActionButton(if (t.parts.size > 1) "Use longest piece" else "Use in a route", Icons.Route, onClick = {
                scope.launch {
                    val plan = withContext(Dispatchers.Default) { PlanMath.trackDraft(t) } ?: return@launch
                    actions.update { if (it.route == Route.Track(id)) it.startPlan(plan) else it }
                }
            })
        }
        // Said once, where it is seen: how far the line can be trusted on the ground.
        if (t.isDefaultGeometry) Note("This line is approximate in places. Follow the track and its markers on the ground.")
        if (t.clipped) Note("The map's DOC data stops part-way along this track.")
    }
    TripDownload(t.name, t.bounds, actions) { t.parts }
    ElevationSection(t.parts, SourceKind.DOC_OUT_SR_4326, below = { LineStops(t.parts, doc, actions, live.guide); WalksOnTrack(t, live.guide, actions) }) {
        if (t.parts.size > 1) Fact("Pieces", "DOC maps this track in ${t.parts.size} pieces that may not join")
        t.qualityNote?.let { Fact("Line drawn", it) }
        t.first("PUBLIC_USE")?.let { Fact("Public use", it) }
        Fact("DOC asset", t.assetId)
        DocSource(doc)
    }
}
