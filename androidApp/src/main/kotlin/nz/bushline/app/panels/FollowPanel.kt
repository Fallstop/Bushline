package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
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
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.route.ElevationProfile
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection
import kotlin.math.roundToInt

/** The compact follow strip: where you are along the chosen section, and whether that is trustworthy. */
@Composable
fun ColumnScope.FollowPanel(state: ShellState, live: LiveUi, pack: InstalledPack?, expanded: Boolean, actions: ShellActions) {
    val ui = live.recording ?: return
    val track = pack?.tracks?.firstOrNull { it.id == ui.section.routeId }
    val status = FollowStatusRules.of(ui, live.now)
    if (ui.state == SessionState.STOPPED) return EndedCard(ui, actions)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).heightIn(min = 52.dp).clickable(role = Role.Button, onClickLabel = "Show details") { actions.update { it.cycleDetent() } }
                .semantics(mergeDescendants = true) { contentDescription = summary(ui, status) }.testTag("follow-summary"),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Eyebrow("Following · ${ui.title}", Modifier.weight(1f, fill = false))
                StatusPill(status)
            }
            val p = ui.lastAccepted
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // An untrusted distance is dimmed and says it is the last match, not where you are now.
                Text(p?.let { "${Units.distance(it.remainingMetres)} left" } ?: "— left",
                    style = Type.readout.copy(fontSize = 24.sp, color = if (status.trusted) Alidade.Ink else Alidade.Ink3))
                Text((if (p != null && !status.trusted) "last matched · " else "") +
                    (p?.let { "${Units.distance(it.sectionTravelledMetres)} of " } ?: "of ") + Units.distance(ui.lengthMetres),
                    style = Type.mono, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
        if (ui.state == SessionState.ACTIVE) IconAction(Icons.Pause, "Pause recording", actions.live.pauseFollowing)
        else IconAction(Icons.Play, "Resume recording", actions.live.resumeFollowing)
    }
    SectionBar(ui, status.trusted)
    if (ui.recovered) Note("Bushline was closed while recording, so nothing was recorded meanwhile. Resuming starts a new part; the gap is kept.")
    if (!expanded) return
    if (state.confirm == Confirm.EndRecording) {
        Text("End this recording? It stays saved on this device.", style = Type.label, modifier = Modifier.padding(top = 10.dp))
        ActionRow {
            ActionButton("Keep recording", null, onClick = { actions.update { it.copy(confirm = null) } })
            ActionButton("End", Icons.Stop, onClick = actions.live.endFollowing, primary = true)
        }
    } else ActionRow {
        if (ui.state == SessionState.ACTIVE) ActionButton("Pause", Icons.Pause, onClick = actions.live.pauseFollowing)
        else ActionButton("Resume", Icons.Play, onClick = actions.live.resumeFollowing, primary = true)
        ActionButton("End", Icons.Stop, onClick = { actions.update { it.copy(confirm = Confirm.EndRecording) } })
        live.location.fix?.let { f -> ActionButton("Centre", Icons.Locate, onClick = { actions.command(MapCommand.CenterOn(f.latitude, f.longitude)) }) }
    }
    FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (track?.clipped == true) Flag("DOC record clipped at pack edge: the section may stop short of the real track", warn = true)
        if (track?.isDefaultGeometry == true) Flag("Script-generated geometry", warn = true)
        if (track != null && track.parts.size > 1) Flag("Part ${ui.section.partId.removePrefix("part-")} of ${track.parts.size}, not joined")
    }
    Section("This section")
    Fact("Track", ui.title + if (ui.section.direction == TravelDirection.REVERSE) " · reversed from the recorded direction" else "")
    Fact("Section", "${Units.distance(ui.section.startMetres)} to ${Units.distance(ui.section.endMetres)} along the part")
    Fact("Along section", ui.lastAccepted?.let { "${Units.distance(it.sectionTravelledMetres)}: position along the section, not distance walked" }
        ?: "Not matched to the section yet")
    Profile(ui)
    Section("Position")
    val fix = ui.lastFix
    Fact("Last fix", fix?.let { "${LiveText.age(live, it)} ago · " + (it.horizontalAccuracyMetres?.let { a -> "±${a.roundToInt()} m (68%)" } ?: "accuracy unknown") } ?: "None yet")
    Fact("Course", fix?.bearingDegreesTrue?.let { "${Units.degrees(it)} true, from GNSS movement" } ?: "Not reported (needs movement)")
    Fact("Compass", LiveText.compass(live, state.compass)?.description ?: "Off. Tap the heading tape to turn it on.")
    Fact("GNSS height", fix?.altitude?.takeIf { it.datum == HeightDatum.WGS84_ELLIPSOID }?.let { h ->
        "${Units.number(h.metres)} m above the WGS84 ellipsoid, not sea level" + (fix.verticalAccuracyMetres?.let { " · ±${it.roundToInt()} m" } ?: "")
    } ?: "Not reported")
    Fact("Recording", "${ui.fixCount} fixes saved on this device" + gapNote(ui.lastGap))
    if (!live.notificationsAllowed) Note("Notifications are off, so recording controls only appear here and in the system's active apps list.")
    ui.problem?.let { Note(it) }
}

private fun summary(ui: RecordingUi, s: FollowStatus): String {
    val where = FollowText.remaining(ui, s)?.let { "$it of ${Units.distance(ui.lengthMetres)}" } ?: "Not matched to the section yet"
    return "Following ${ui.title}. ${s.label}. $where. Show details."
}

private fun gapNote(g: GapReason?) = when (g) {
    GapReason.LOST_FIX -> " · fix lost, gap recorded"
    GapReason.PROVIDER_DISABLED -> " · location turned off, gap recorded"
    GapReason.PERMISSION_LOST -> " · permission lost, gap recorded"
    GapReason.PROCESS_RESTART -> " · app was closed, gap recorded"
    GapReason.REBOOT -> " · device restarted, gap recorded"
    else -> ""
}

@Composable
private fun StatusPill(s: FollowStatus) {
    Text(
        s.label.uppercase(), style = Type.eyebrow.copy(color = Color.White, letterSpacing = 0.8.sp),
        modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(6.dp)).background(when (s.tone) { FollowTone.GOOD -> Alidade.Good; FollowTone.WARN -> Alidade.MarkerInk; FollowTone.NEUTRAL -> Alidade.Ink2 }).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Travelled share of the section; dimmed when the latest fix is not a trusted match. */
@Composable
private fun SectionBar(ui: RecordingUi, trusted: Boolean) {
    val fraction = ui.lastAccepted?.let { if (ui.lengthMetres > 0) (it.sectionTravelledMetres / ui.lengthMetres).coerceIn(0.0, 1.0) else 1.0 }
    Canvas(Modifier.fillMaxWidth().height(10.dp).padding(vertical = 2.dp).semantics {
        contentDescription = fraction?.let { "${(it * 100).roundToInt()}% along the section" } ?: "Progress unknown"
    }) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        if (fraction != null) {
            val tone = if (trusted) Alidade.Fix else Alidade.Ink3
            drawRoundRect(tone.copy(alpha = 0.35f), size = Size(size.width * fraction.toFloat(), size.height), cornerRadius = r)
            val x = size.width * fraction.toFloat()
            drawCircle(tone, radius = size.height * 0.9f, center = Offset(x, size.height / 2))
        }
    }
}

/** An elevation cursor only when every vertex carries a verified height of one datum. */
@Composable
private fun Profile(ui: RecordingUi) {
    val heights = ui.section.vertices.map { it.elevation }
    val datum = heights.firstOrNull()?.datum
    val profile = if (heights.all { it != null && it.datum == datum } && datum != HeightDatum.SOURCE_UNKNOWN)
        ElevationProfile.from(ui.section.vertices.map { LatLon(it.latitude, it.longitude, it.elevation!!.metres) }) else null
    if (profile == null) return Fact("Elevation", "Unknown: this track has no verified elevation data")
    ProfileChart(profile, height = 72.dp, highlight = ui.section.startMetres..ui.section.endMetres, cursor = ui.lastAccepted?.originalDistanceMetres)
}

@Composable
private fun ColumnScope.EndedCard(ui: RecordingUi, actions: ShellActions) {
    CardHead(eyebrow = if (ui.problem != null) "Recording stopped" else "Recording ended", title = ui.title)
    Text(ui.problem ?: "${ui.fixCount} fixes saved on this device. Gaps are kept as gaps, never joined.", style = Type.body)
    ActionRow { ActionButton("Done", Icons.Check, onClick = actions.live.dismissFollowing, primary = true) }
}
