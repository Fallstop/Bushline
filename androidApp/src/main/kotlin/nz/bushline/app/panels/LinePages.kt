package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import nz.bushline.app.elevation.ProfileState
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.route.WalkingTime
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.shell.FollowDefaults
import nz.bushline.app.shell.track
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.share.Sharing
import nz.bushline.app.theme.Icons
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.plan.Exchange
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
    val r = live.yours.routes.firstOrNull { it.id == id } ?: return Header("Route removed", null, nav)
    val context = LocalContext.current
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    val parts = remember(r.legs) { routeParts(r) }
    val profile = rememberProfile(parts, routeSource(r))
    var renaming by rememberSaveable(id) { mutableStateOf(false) }
    val confirming = state.confirm == Confirm.Delete(Route.SavedRoute(id))
    PeekArea {
        if (renaming) RenameField(r.name) { name ->
            name?.let { actions.live.yours.saveRoute(r.copy(name = it, updatedMillis = System.currentTimeMillis())) {} }
            renaming = false
        } else Header(r.name, null, nav)
        // The numbers take the full width of the page, as the buttons under them do; past a back control four would not fit.
        Readings(routeReadings(r, profile.state.value), ReadingsKind.Line)
        LegText.trackless(r.legs)?.let { Trackless(it) }
        ActionRow {
            ActionButton("Follow", Icons.Play, primary = true, onClick = {
                if (!busy) PlanMath.section(r, live.location.fix?.point)?.let { actions.live.startFollowing(it, r.name) }
            })
            ActionButton("Edit", Icons.Edit, onClick = {
                // A route drawn with following off must not be re-snapped just by opening it for editing.
                actions.update { it.startPlan(PlanMath.editDraft(r)) }
            })
            RoundIcon(Icons.Share, "Share ${r.name} as GPX", { Sharing.gpx(context, r.name, Exchange.routeGpx(r)) })
            RoundIcon(Icons.Frame, "Show the whole route", { BoundingBox.around(r.line)?.let(actions.frame) })
            MoreMenu(r.name, listOf(
                MenuChoice("Rename", Icons.Edit) { renaming = true },
                MenuChoice("Delete", Icons.Trash) { actions.update { it.copy(confirm = Confirm.Delete(Route.SavedRoute(id))) } },
            ), plain = false)
        }
        if (confirming) DeleteRow("route", true, ask = {},
            cancel = { actions.update { it.copy(confirm = null) } },
            delete = { actions.live.yours.deleteRoute(id); actions.update { it.copy(confirm = null).back() } })
        if (busy) Note("End the walk you're recording to follow this.")
        else if (parts.size > 1) Note("This route has gaps. Follow guides you along the piece you're on, one at a time.")
    }
    LegText.notes(r.legs, LegText.straightLegs(r.legs), dashed = false).forEach { Note(it) }
    RouteElevation(r, parts, profile) {
        r.legs.forEachIndexed { i, leg ->
            Fact("Leg ${i + 1}", LegText.leg(leg) ?: (Units.distance(leg.length) + when (leg.mode) {
                LegMode.FOLLOWS_LINE -> " along ${PlanMath.along(leg.lineIds, doc)}"
                LegMode.IMPORTED -> " as in the file"
                LegMode.STRAIGHT -> if (RoutePlanner.isGap(r.legs, i)) " gap, not counted" else " straight across country"
            }))
        }
        if (routeReadings(r, profile.state.value).size > 1) Fact("Walking time", "An estimate: 4 km an hour, 300 m an hour up and 500 m down, combined by the DIN 33466 hiking rule")
        ImportedFacts(r)
    }
}

/** Distance always; walking time, climb and descent once the map's heights are read. */
fun routeReadings(r: SavedRoute, state: ProfileState): List<Reading> {
    val distance = reading(Units.distance(r.length), "distance")
    val p = (state as? ProfileState.Ready)?.profile?.takeIf { it.hasHeights } ?: return listOf(distance)
    val time = WalkingTime.label(WalkingTime.hours(r.length, p.ascentMetres, p.descentMetres))
    return listOf(
        distance,
        reading(time, "walking", "Walking time, estimated, $time"),
        reading("${Units.number(p.ascentMetres)} m", "climb"),
        reading("${Units.number(p.descentMetres)} m", "descent"),
    )
}

@Composable
fun ColumnScope.WalkPage(id: String, state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val w = live.walks.firstOrNull { it.id == id } ?: return Header("Walk removed", null, nav)
    val context = LocalContext.current
    PeekArea {
        Header(w.title, listOf(Formats.day(w.startedMillis), Units.distance(w.distance), Formats.duration(w.endedMillis - w.startedMillis)).joinToString(" · "),
            nav, kicker = "Your walk")
        ActionRow {
            ActionButton("Share GPX", Icons.Share, primary = true, onClick = { Sharing.gpx(context, w.title, Exchange.recordingGpx(w)) })
            RoundIcon(Icons.Frame, "Show the whole walk", { BoundingBox.around(w.runs.flatten().map { it.at })?.let(actions.frame) })
        }
        if (!w.finished) Note("This recording stopped unexpectedly; it is kept up to the last position saved.")
        if (w.runs.size == 2) Note("The phone lost your position once; that stretch is left as a gap.")
        else if (w.runs.size > 2) Note("The phone lost your position ${w.runs.size - 1} times; those stretches are left as gaps.")
    }
    val runs = androidx.compose.runtime.remember(w.runs) { w.runs.map { run -> run.map { LatLon(it.at.lat, it.at.lon) } } }
    ElevationSection(runs, SourceKind.GNSS) {
        Fact("Started", Formats.time(w.startedMillis))
        Fact("Ended", Formats.time(w.endedMillis))
        Fact("Positions", "${w.fixCount} saved")
    }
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
    val status = t.userStatus?.lowercase()?.replaceFirstChar(Char::uppercase)
    PeekArea {
        Header(t.name, listOfNotNull(Units.distance(t.lengthMeters), t.category, status).joinToString(" · "), nav, kicker = "DOC track")
        ActionRow {
            ActionButton("Follow", Icons.Play, primary = true, onClick = {
                actions.update { it.follow(t.id, FollowDefaults.draft(t, FollowDefaults.near(live))) }; t.bounds?.let(actions.frame)
            })
            ActionButton("Use in a route", Icons.Route, onClick = {
                val part = t.parts.maxByOrNull { nz.bushline.shared.geo.Polyline.length(it) } ?: return@ActionButton
                actions.update { it.startPlan(PlanDraft(points = listOf(part.first(), part.last()))) }
            })
        }
        // Said once, where it is seen: how far the line can be trusted on the ground.
        if (t.isDefaultGeometry) Note("This line is approximate in places. Follow the track and its markers on the ground.")
        if (t.clipped) Note("The map's DOC data stops part-way along this track.")
    }
    ElevationSection(t.parts, SourceKind.DOC_OUT_SR_4326, below = { TrackStops(t, doc, actions); WalksOnTrack(t, live.guide, actions) }) {
        if (t.parts.size > 1) Fact("Pieces", "DOC maps this track in ${t.parts.size} pieces that may not join")
        t.qualityNote?.let { Fact("Line drawn", it) }
        t.first("PUBLIC_USE")?.let { Fact("Public use", it) }
        Fact("DOC asset", t.assetId)
        DocSource(doc)
    }
}
