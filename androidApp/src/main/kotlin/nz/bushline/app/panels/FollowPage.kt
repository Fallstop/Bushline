package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.FollowDefaults
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.track
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection

/**
 * Getting ready to follow a DOC track. The usual case is one tap: Start walk, from the end nearest you
 * (see [FollowDefaults]). The other way, another piece of a track DOC maps in pieces, or only part of
 * the way are secondary. Pieces are never joined, because DOC does not promise they connect.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.FollowPage(trackId: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val track = doc?.track(trackId)
    val draft = state.draft?.takeIf { it.trackId == trackId && track != null && it.partIndex in track.parts.indices }
    if (track == null || draft == null) return Header("Follow", null, nav)
    val set = { d: SectionDraft -> actions.update { it.copy(draft = d) } }
    val length = SectionChoice.partLength(track, draft.partIndex)
    val def = SectionChoice.definition(track, doc.revision, draft)
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    val (from, to) = FollowDefaults.ends(track, draft.partIndex, draft.direction)
    val loop = Geodesy.distance(from, to) < 50
    val start = FollowDefaults.endName(from, to, doc)
    val way = if (loop) "loop from $start" else "from $start to ${FollowDefaults.endName(to, from, doc)}"
    val here = FollowDefaults.near(live)
    val nearest = !loop && here != null && Geodesy.distance(here, from) <= Geodesy.distance(here, to)
    val whole = def.endMetres - def.startMetres >= length - 1
    PeekArea {
        Header(track.name, "${Units.distance(def.endMetres - def.startMetres)}${if (whole) "" else " of ${Units.distance(length)}"} · $way",
            nav.copy(nested = true), kicker = "Follow")
        if (nearest) Text("Starts at the end nearest you.", style = Type.small, modifier = Modifier.padding(top = 4.dp))
        if (busy) Note("End the walk you're recording first.")
        else if (live.location.access == LocationAccess.APPROXIMATE) Note("Following needs precise location. Start walk asks for it.")
        ActionRow {
            ActionButton("Start walk", Icons.Play, primary = true, modifier = Modifier.testTag("start-walk"), onClick = {
                if (!busy) actions.live.startFollowing(def, track.name + if (track.parts.size > 1) " (piece ${draft.partIndex + 1})" else "")
            })
            if (!loop) ActionButton("Other way", Icons.Swap, onClick = {
                set(draft.copy(direction = if (draft.direction == TravelDirection.FORWARD) TravelDirection.REVERSE else TravelDirection.FORWARD))
            })
        }
    }
    // Said once, plainly: these change how far the line on the map can be trusted on the ground.
    if (track.isDefaultGeometry) Note("This line is approximate in places. Follow the track and its markers on the ground.")
    if (track.clipped) Note("The map's DOC data stops part-way along this track, so the line may end early.")
    if (track.parts.size > 1) {
        Section("Which piece")
        Text("DOC maps this track in ${track.parts.size} separate pieces. Bushline follows one at a time.", style = Type.meta)
        FlowRow(Modifier.padding(top = 4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            track.parts.indices.forEach { i ->
                Choice("Piece ${i + 1}", Units.distance(SectionChoice.partLength(track, i)), i == draft.partIndex) {
                    set(SectionDraft(track.id, i, draft.direction))
                }
            }
        }
    }
    Disclosure("Only part of the way", Modifier.testTag("part-of-the-way")) {
        Text("Drag the ends to walk a shorter stretch. Left is where you start.", style = Type.meta)
        // Shown in walking order, so the left thumb is always where the walk begins.
        val rev = draft.direction == TravelDirection.REVERSE
        val a = if (rev) length - def.endMetres else def.startMetres
        val b = if (rev) length - def.startMetres else def.endMetres
        Stretch(a.toFloat(), b.toFloat(), length.toFloat().coerceAtLeast(1f), "Walk from ${Units.distance(a)} to ${Units.distance(b)} along the track") { r ->
            val s = r.start.toDouble(); val e = r.endInclusive.toDouble()
            set(if (rev) draft.copy(startMetres = length - e, endMetres = length - s) else draft.copy(startMetres = s, endMetres = e))
        }
        Row(Modifier.fillMaxWidth()) {
            Text("Start at ${Units.distance(a)}", style = Type.small, modifier = Modifier.weight(1f))
            Text("Finish at ${Units.distance(b)}", style = Type.small, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
    }
    Note("Bushline records your walk while you follow, with the screen off too. Pause or end it here or from the notification.")
}

@Composable
private fun Choice(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.clip(shape).background(if (selected) Alidade.Tint else Alidade.Sheet)
                .border(if (selected) 1.5.dp else 1.dp, if (selected) Alidade.Ink else Alidade.Line, shape).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = Type.label.copy(fontSize = 13.sp, color = if (selected) Alidade.Ink else Alidade.Ink2))
            Text("  $detail", style = Type.small)
        }
    }
}

/** A thin rule with two small thumbs, closer to a ruler than Material's chunky default. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Stretch(start: Float, end: Float, max: Float, label: String, onChange: (ClosedFloatingPointRange<Float>) -> Unit) {
    val thumb = @Composable { _: RangeSliderState ->
        Box(Modifier.size(22.dp).shadow(3.dp, CircleShape).background(Alidade.Paper, CircleShape).border(2.dp, Alidade.Ink, CircleShape))
    }
    RangeSlider(
        value = start..end, valueRange = 0f..max, onValueChange = onChange,
        startThumb = thumb, endThumb = thumb,
        track = { st ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val span = (st.valueRange.endInclusive - st.valueRange.start).coerceAtLeast(1f)
                val a = (st.activeRangeStart - st.valueRange.start) / span * size.width
                val b = (st.activeRangeEnd - st.valueRange.start) / span * size.width
                val r = CornerRadius(size.height / 2)
                drawRoundRect(Alidade.Line, cornerRadius = r)
                drawRoundRect(Alidade.Ink, topLeft = Offset(a, 0f), size = Size(b - a, size.height), cornerRadius = r)
            }
        },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}
