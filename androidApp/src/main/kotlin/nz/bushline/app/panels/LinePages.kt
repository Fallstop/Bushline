package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Confirm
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

@Composable
fun ColumnScope.SavedRoutePage(id: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val r = live.yours.routes.firstOrNull { it.id == id } ?: return Header("Route removed", null, nav)
    val context = LocalContext.current
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    PeekArea {
        Header(r.name, "${Units.distance(r.length)} · ${routeFacts(r)}", nav, kicker = "Your route")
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
        }
        if (busy) Note("End the walk you're recording to follow this.")
        else if (RoutePlanner.parts(r.legs).size > 1) Note("This route has gaps. Follow guides you along the piece you're on, one at a time.")
    }
    if (r.legs.indices.any { r.legs[it].mode == LegMode.STRAIGHT && !RoutePlanner.isGap(r.legs, it) })
        Note("Dashed legs are straight lines, not tracks. Check the ground before you go.")
    RouteElevation(r) {
        r.legs.forEachIndexed { i, leg ->
            Fact("Leg ${i + 1}", Units.distance(leg.length) + when (leg.mode) {
                LegMode.FOLLOWS_LINE -> " along ${PlanMath.along(leg.lineIds, doc)}"
                LegMode.IMPORTED -> " as in the file"
                LegMode.STRAIGHT -> if (RoutePlanner.isGap(r.legs, i)) " gap, not counted" else " straight across country"
            })
        }
        ImportedFacts(r)
    }
    Section("Name")
    NameField(r.name) { actions.live.yours.saveRoute(r.copy(name = it, updatedMillis = System.currentTimeMillis())) {} }
    DeleteRow("route", state.confirm == Confirm.Delete(Route.SavedRoute(id)),
        ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.SavedRoute(id))) } },
        cancel = { actions.update { it.copy(confirm = null) } },
        delete = { actions.live.yours.deleteRoute(id); actions.update { it.copy(confirm = null).back() } })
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
    ElevationSection(t.parts, SourceKind.DOC_OUT_SR_4326, below = { TrackStops(t, doc, actions) }) {
        if (t.parts.size > 1) Fact("Pieces", "DOC maps this track in ${t.parts.size} pieces that may not join")
        t.qualityNote?.let { Fact("Line drawn", it) }
        t.first("PUBLIC_USE")?.let { Fact("Public use", it) }
        Fact("DOC asset", t.assetId)
        DocSource(doc)
    }
}
