package nz.bushline.app.panels

import androidx.compose.ui.semantics.hideFromAccessibility

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import nz.bushline.shared.geo.LatLon
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.tracking.ProjectionStatus
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.track
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.locateLabel
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.FollowStatus
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.FollowText
import nz.bushline.app.tracking.FollowTone
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.shared.format.Units
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState
import kotlin.math.roundToInt

/** Following: one glanceable strip of how far is left and whether to trust it; the rest is one tap up. */
@Composable
fun ColumnScope.FollowPanel(state: ShellState, live: LiveUi, doc: DocSnapshot?, actions: ShellActions) {
    val ui = live.recording ?: return
    if (ui.state == SessionState.STOPPED) return EndedCard(ui, live, actions)
    val section = ui.section ?: return WalkPanel(state, live, actions)
    val track = doc?.track(section.routeId)
    val status = FollowStatusRules.of(ui, live.now)
    val line = sectionLine(section)
    PeekArea {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Show details") { actions.update { it.cycleDetent() } }
                    .semantics(mergeDescendants = true) { contentDescription = summary(ui, status) }.testTag("follow-summary"),
            ) {
                // The summary above says all of this as one sentence; the pieces are not read again after it.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { hideFromAccessibility() }) {
                    StatusPill(status)
                    Text(status.away?.let { "${Units.distance(it)} from line" } ?: ui.title, style = Type.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                }
                val p = ui.lastAccepted
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 2.dp).semantics { hideFromAccessibility() }) {
                    // An untrusted distance is dimmed and says it is the last match, not where you are now.
                    Text(Units.distance(p?.remainingMetres ?: ui.lengthMetres),
                        style = Type.big.copy(fontSize = 32.sp, lineHeight = 34.sp, color = if (status.trusted) Alidade.Ink else Alidade.Ink3))
                    Text(if (p == null) " long · not on it yet" else " left", style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
                    if (p != null) Text((if (!status.trusted) "  last matched · " else "  ") +
                        "${Units.distance(p.sectionTravelledMetres)} of " + Units.distance(ui.lengthMetres),
                        style = Type.meta.copy(fontFeatureSettings = "tnum"), modifier = Modifier.padding(bottom = 5.dp), maxLines = 1)
                }
            }
            PlayPause(ui.state == SessionState.ACTIVE, actions)
        }
        SectionBar(ui, status.trusted)
        if (status.trusted) ui.lastAccepted?.let { NextStop(section, doc, actions, live.guide, it.sectionTravelledMetres, line) }
        remember(section) { nz.bushline.app.shell.LegText.warning(section) }?.let { Trackless(it) }
        if (ui.recovered) Note("Bushline was closed while recording. Resuming carries on, with the time it was closed left as a gap.")
    }
    if (ui.status == ProjectionStatus.DISCONTINUITY && ui.state == SessionState.ACTIVE &&
        ui.lastGap == null && ui.rejection == null && ui.lastFix?.let(live::isFresh) == true) {
        Note("Your position jumped along the line. Check the map before starting a new match here.")
        ActionButton("Match here", Icons.Locate, onClick = { actions.live.reanchor(ui.sessionId) })
    } else if (ui.status == ProjectionStatus.AMBIGUOUS && ui.state == SessionState.ACTIVE && ui.lastFix?.let(live::isFresh) == true) {
        Note("More than one part of the route is close. Progress will update when the paths separate.")
    }
    EndControls(state, live, actions)
    if (ui.fixCount > 0) {
        val elapsed = FollowText.elapsedMillis(ui, live.now, System.currentTimeMillis())?.let(Formats::duration)
        Fact("Recorded", listOfNotNull(Units.distance(ui.walkedMetres), elapsed).joinToString(" · "))
    }
    if (track?.isDefaultGeometry == true) Note("This line is approximate in places. Follow the track and its markers on the ground.")
    if (track?.clipped == true) Note("The map's DOC data stops part-way along this track, so the line may end early.")
    if (line != null) Profile(ui, section, status.trusted, live, line)
    Freshness(ui, live)
}

/** End walk asks once, in place; the centre button is there whenever there is a position to centre on. */
@Composable
internal fun ColumnScope.EndControls(state: ShellState, live: LiveUi, actions: ShellActions) {
    if (state.confirm == Confirm.EndRecording) {
        Text("End this walk? It's saved in your Library.", style = Type.label, modifier = Modifier.padding(top = 14.dp))
        ActionRow {
            ActionButton("Keep going", null, onClick = { actions.update { it.copy(confirm = null) } })
            ActionButton("End walk", Icons.Stop, onClick = actions.live.endFollowing, primary = true)
        }
    } else ActionRow(Modifier.padding(top = 4.dp)) {
        ActionButton("End walk", Icons.Stop, onClick = { actions.update { it.copy(confirm = Confirm.EndRecording) } })
        val scope = rememberCoroutineScope()
        live.recording?.let { ui ->
            if (ui.section != null || ui.fixCount >= 2) RoundIcon(Icons.Frame,
                if (ui.section != null) "Show the followed section" else "Show the recorded walk", {
                    scope.launch {
                        withContext(Dispatchers.Default) {
                            val line = ui.section?.let { SectionChoice.line(it) } ?: ui.trail.asSequence().flatten().asIterable()
                            BoundingBox.around(line)
                        }?.let(actions.frame)
                    }
                })
        }
        if (live.location.fix != null) RoundIcon(Icons.Locate, locateLabel(state, live), actions.live.locate, primary = state.keepCentred)
    }
}

/** How old the last position is, and anything that stops the recording working as expected. */
@Composable
internal fun ColumnScope.Freshness(ui: RecordingUi, live: LiveUi) {
    val fix = ui.lastFix
    Fact("Last position", fix?.let { "${LiveText.age(live, it)} ago" + (it.horizontalAccuracyMetres?.let { a -> ", within ${a.roundToInt()} m" } ?: "") + gapNote(ui.lastGap) }
        ?: "None yet")
    if (!live.notificationsAllowed) Note("Notifications are off, so the recording controls are only here.")
    ui.problem?.let { Note(it) }
}

private fun summary(ui: RecordingUi, s: FollowStatus): String {
    val where = FollowText.remaining(ui, s)?.let { "$it of ${Units.distance(ui.lengthMetres)}" } ?: "Not matched to the section yet"
    val away = s.away?.let { " ${Units.distance(it)} from line." }.orEmpty()
    return "Following ${ui.title}. ${s.label}.$away $where."
}

private fun gapNote(g: GapReason?) = when (g) {
    GapReason.LOST_FIX -> " · lost for a while, left as a gap"
    GapReason.PROVIDER_DISABLED -> " · location was off, left as a gap"
    GapReason.PERMISSION_LOST -> " · location was not allowed, left as a gap"
    GapReason.PROCESS_RESTART -> " · Bushline was closed, left as a gap"
    GapReason.REBOOT -> " · the phone restarted, left as a gap"
    else -> ""
}

@Composable
internal fun PlayPause(active: Boolean, actions: ShellActions) {
    Box(
        Modifier.size(56.dp).clip(CircleShape).background(if (active) Alidade.Ink else Alidade.Marker)
            .clickable(role = Role.Button, onClick = if (active) actions.live.pauseFollowing else actions.live.resumeFollowing)
            .semantics { contentDescription = if (active) "Pause recording" else "Resume recording" },
        contentAlignment = Alignment.Center,
    ) { Icon(if (active) Icons.Pause else Icons.Play, null, tint = if (active) Color.White else Alidade.OnMarker, modifier = Modifier.size(24.dp)) }
}

@Composable
internal fun StatusPill(s: FollowStatus) {
    Text(
        s.label, style = Type.small.copy(color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp),
        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(when (s.tone) {
            FollowTone.GOOD -> Alidade.Good; FollowTone.WARN -> Alidade.MarkerInk; FollowTone.NEUTRAL -> Alidade.Ink2
        }).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Travelled share of the section; dimmed when the latest fix is not a trusted match. */
@Composable
private fun SectionBar(ui: RecordingUi, trusted: Boolean) {
    val fraction = ui.lastAccepted?.let { if (ui.lengthMetres > 0) (it.sectionTravelledMetres / ui.lengthMetres).coerceIn(0.0, 1.0) else 1.0 }
    Canvas(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).height(8.dp).semantics {
        contentDescription = fraction?.let { "${(it * 100).roundToInt()}% along the section" } ?: "Progress unknown"
    }) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        if (fraction != null) {
            val tone = if (trusted) Alidade.Fix else Alidade.Ink3
            val x = size.width * fraction.toFloat()
            drawRoundRect(tone.copy(alpha = 0.4f), size = Size(x, size.height), cornerRadius = r)
            drawCircle(Color.White, radius = size.height * 1.05f, center = Offset(x, size.height / 2))
            drawCircle(tone, radius = size.height * 0.75f, center = Offset(x, size.height / 2))
        }
    }
}

/** Terrain along the section from the map's elevation data, with you placed on it by your matched distance. */
@Composable
private fun Profile(ui: RecordingUi, section: SectionDefinition, trusted: Boolean, live: LiveUi, line: List<List<LatLon>>) {
    // The same coordinate claims as the route and track pages make for the same geometry.
    val route = live.yours.routes.firstOrNull { "route:${it.id}" == section.routeId }
    val source = when {
        section.routeId.startsWith("walk:") -> SourceKind.GNSS
        !section.routeId.startsWith("route:") -> SourceKind.DOC_OUT_SR_4326
        route?.imported != null || route?.legs?.any { it.mode == nz.bushline.shared.plan.LegMode.IMPORTED } == true -> SourceKind.DOCUMENTED_GEOMETRY
        else -> SourceKind.MAP_SELECTION
    }
    val you = ui.lastAccepted?.let { if (ui.lengthMetres > 0) it.sectionTravelledMetres / ui.lengthMetres else 0.0 }
    ElevationSection(line, source, youFraction = you, youTrusted = trusted, compact = true)
}

@Composable
private fun ColumnScope.EndedCard(ui: RecordingUi, live: LiveUi, actions: ShellActions) {
    val walk = live.walks.firstOrNull { it.id == ui.sessionId }
    val summary = when {
        ui.problem != null -> ui.problem
        ui.fixCount == 0 -> "No positions were recorded."
        else -> listOfNotNull(
            Units.distance(ui.walkedMetres),
            walk?.let { Formats.duration(it.endedMillis - it.startedMillis) },
            if (walk == null) "Saving to Walks…" else "Saved to Walks",
        ).joinToString(" · ")
    }
    PeekArea {
        PageHeader(ui.title, summary, kicker = if (ui.problem != null) "Recording stopped" else "Walk ended")
        ActionRow {
            ActionButton("Done", Icons.Check, onClick = actions.live.dismissFollowing, primary = true)
            if (walk != null && ui.fixCount > 0) ActionButton("View walk", Icons.Walk, onClick = {
                actions.live.dismissFollowing()
                actions.update { it.open(Route.Recording(walk.id)) }
                walk.bounds?.let(actions.frame)
            })
        }
    }
}
