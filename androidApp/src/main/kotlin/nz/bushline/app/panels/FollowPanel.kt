package nz.bushline.app.panels

import androidx.compose.ui.semantics.hideFromAccessibility

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import nz.bushline.app.shell.MapCommand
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
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection
import kotlin.math.roundToInt

/** Following: one glanceable strip of where you are along the section and whether to trust it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.FollowPanel(state: ShellState, live: LiveUi, doc: DocSnapshot?, actions: ShellActions) {
    val ui = live.recording ?: return
    val track = doc?.track(ui.section.routeId)
    val status = FollowStatusRules.of(ui, live.now)
    if (ui.state == SessionState.STOPPED) return EndedCard(ui, actions)
    PeekArea {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Show details") { actions.update { it.cycleDetent() } }
                    .semantics(mergeDescendants = true) { contentDescription = summary(ui, status) }.testTag("follow-summary"),
            ) {
                // The summary above says all of this as one sentence; the pieces are not read again after it.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { hideFromAccessibility() }) {
                    StatusPill(status)
                    Text(ui.title, style = Type.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                }
                val p = ui.lastAccepted
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 2.dp).semantics { hideFromAccessibility() }) {
                    // An untrusted distance is dimmed and says it is the last match, not where you are now.
                    Text(p?.let { Units.distance(it.remainingMetres) } ?: "—",
                        style = Type.big.copy(fontSize = 32.sp, lineHeight = 34.sp, color = if (status.trusted) Alidade.Ink else Alidade.Ink3))
                    Text(" left", style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
                    Text((if (p != null && !status.trusted) "  last matched · " else "  ") +
                        (p?.let { "${Units.distance(it.sectionTravelledMetres)} of " } ?: "of ") + Units.distance(ui.lengthMetres),
                        style = Type.mono, modifier = Modifier.padding(bottom = 5.dp), maxLines = 1)
                }
            }
            PlayPause(ui.state == SessionState.ACTIVE, actions)
        }
        SectionBar(ui, status.trusted)
        if (ui.recovered) Note("Bushline was closed while recording. Resuming starts a new part; the gap is kept.")
    }
    if (state.confirm == Confirm.EndRecording) {
        Text("End this recording? It stays saved on this device.", style = Type.label, modifier = Modifier.padding(top = 14.dp))
        ActionRow {
            ActionButton("Keep going", null, onClick = { actions.update { it.copy(confirm = null) } })
            ActionButton("End", Icons.Stop, onClick = actions.live.endFollowing, primary = true)
        }
    } else ActionRow(Modifier.padding(top = 4.dp)) {
        ActionButton("End", Icons.Stop, onClick = { actions.update { it.copy(confirm = Confirm.EndRecording) } })
        live.location.fix?.let { f -> ActionButton("Centre", Icons.Locate, onClick = { actions.command(MapCommand.CenterOn(f.latitude, f.longitude)) }) }
    }
    val flags = listOfNotNull(
        if (track?.clipped == true) "Clipped at map edge" to true else null,
        if (track?.isDefaultGeometry == true) "Script-generated geometry" to true else null,
        if (track != null && track.parts.size > 1) "Part ${ui.section.partId.removePrefix("part-")} of ${track.parts.size}, not joined" to false else null,
        if (ui.section.direction == TravelDirection.REVERSE) "Reversed" to false else null,
    )
    if (flags.isNotEmpty()) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        flags.forEach { (t, w) -> Flag(t, w) }
    }
    Profile(ui, status.trusted, live)
    Section("Position")
    val fix = ui.lastFix
    Fact("Last fix", fix?.let { "${LiveText.age(live, it)} ago · " + (it.horizontalAccuracyMetres?.let { a -> "±${a.roundToInt()} m" } ?: "accuracy unknown") } ?: "None yet")
    Fact("Course", fix?.bearingDegreesTrue?.let { "${Units.degrees(it)} true, from GNSS movement" } ?: "Needs movement")
    Fact("GNSS height", fix?.altitude?.takeIf { it.datum == HeightDatum.WGS84_ELLIPSOID }?.let { h ->
        "${Units.number(h.metres)} m above the WGS84 ellipsoid, not sea level" + (fix.verticalAccuracyMetres?.let { " · ±${it.roundToInt()} m" } ?: "")
    } ?: "Not reported")
    Fact("Recorded", "${ui.fixCount} fixes on this device" + gapNote(ui.lastGap))
    if (!live.notificationsAllowed) Note("Notifications are off, so recording controls are only here.")
    ui.problem?.let { Note(it) }
}

private fun summary(ui: RecordingUi, s: FollowStatus): String {
    val where = FollowText.remaining(ui, s)?.let { "$it of ${Units.distance(ui.lengthMetres)}" } ?: "Not matched to the section yet"
    return "Following ${ui.title}. ${s.label}. $where."
}

private fun gapNote(g: GapReason?) = when (g) {
    GapReason.LOST_FIX -> " · fix lost, gap kept"
    GapReason.PROVIDER_DISABLED -> " · location off, gap kept"
    GapReason.PERMISSION_LOST -> " · permission lost, gap kept"
    GapReason.PROCESS_RESTART -> " · app closed, gap kept"
    GapReason.REBOOT -> " · restarted, gap kept"
    else -> ""
}

@Composable
private fun PlayPause(active: Boolean, actions: ShellActions) {
    Box(
        Modifier.size(56.dp).clip(CircleShape).background(if (active) Alidade.Ink else Alidade.Marker)
            .clickable(role = Role.Button, onClick = if (active) actions.live.pauseFollowing else actions.live.resumeFollowing)
            .semantics { contentDescription = if (active) "Pause recording" else "Resume recording" },
        contentAlignment = Alignment.Center,
    ) { Icon(if (active) Icons.Pause else Icons.Play, null, tint = if (active) Color.White else Alidade.OnMarker, modifier = Modifier.size(24.dp)) }
}

@Composable
private fun StatusPill(s: FollowStatus) {
    Text(
        s.label.uppercase(), style = Type.eyebrow.copy(color = Color.White, letterSpacing = 0.8.sp, fontSize = 10.sp),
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
private fun Profile(ui: RecordingUi, trusted: Boolean, live: LiveUi) {
    val line = remember(ui.section) { listOf(SectionChoice.line(ui.section)) }
    // The same coordinate claims as the route and track pages make for the same geometry.
    val route = live.yours.routes.firstOrNull { "route:${it.id}" == ui.section.routeId }
    val source = when {
        !ui.section.routeId.startsWith("route:") -> SourceKind.DOC_OUT_SR_4326
        route?.legs?.any { it.mode == nz.bushline.shared.plan.LegMode.IMPORTED } == true -> SourceKind.DOCUMENTED_GEOMETRY
        else -> SourceKind.MAP_SELECTION
    }
    val you = ui.lastAccepted?.let { if (ui.lengthMetres > 0) it.sectionTravelledMetres / ui.lengthMetres else 0.0 }
    ElevationSection(line, source, youFraction = you, youTrusted = trusted, compact = true)
}

@Composable
private fun ColumnScope.EndedCard(ui: RecordingUi, actions: ShellActions) {
    PeekArea {
        PageHeader(ui.title, ui.problem ?: "${ui.fixCount} fixes saved on this device", kicker = if (ui.problem != null) "Recording stopped" else "Recording ended")
        ActionRow { ActionButton("Done", Icons.Check, onClick = actions.live.dismissFollowing, primary = true) }
    }
}
