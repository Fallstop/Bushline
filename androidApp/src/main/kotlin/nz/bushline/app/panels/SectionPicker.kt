package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.RangeSliderState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection

/**
 * Choose one continuous DOC part, a direction and a stretch of it. Parts and separate DOC records
 * are never joined into a longer walk; custom routes across records are a later feature.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.SectionPicker(trackId: String, state: ShellState, pack: InstalledPack?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val track = pack?.tracks?.firstOrNull { it.id == trackId }
    val draft = state.draft?.takeIf { it.trackId == trackId && track != null && it.partIndex in track.parts.indices }
    if (track == null || draft == null) return Header("Follow", null, nav)
    val set = { d: SectionDraft -> actions.update { it.copy(draft = d) } }
    val length = SectionChoice.partLength(track, draft.partIndex)
    val def = SectionChoice.definition(track, pack.manifest.revision, draft)
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    PeekArea {
        Header(track.name, "${Units.distance(def.endMetres - def.startMetres)} from the ${SectionChoice.endName(track, draft.partIndex, draft.direction)}",
            nav.copy(nested = true), kicker = "Follow a section")
        if (busy) Note("End the current recording first.")
        if (live.location.access == LocationAccess.APPROXIMATE) Note("Following needs precise location; Start asks for it.")
        ActionRow {
            ActionButton("Start", Icons.Play, primary = true, modifier = Modifier.weight(1f), onClick = {
                if (!busy) actions.live.startFollowing(def, track.name + if (track.parts.size > 1) " (part ${draft.partIndex + 1})" else "")
            })
            RoundIcon(Icons.Swap, "Reverse direction", {
                set(draft.copy(direction = if (draft.direction == TravelDirection.FORWARD) TravelDirection.REVERSE else TravelDirection.FORWARD))
            })
        }
    }
    if (track.parts.size > 1) {
        Section("Part ${draft.partIndex + 1} of ${track.parts.size} · parts are not joined")
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            track.parts.indices.forEach { i ->
                Choice("Part ${i + 1}", Units.distance(SectionChoice.partLength(track, i)), i == draft.partIndex) {
                    set(SectionDraft(track.id, i, draft.direction))
                }
            }
        }
    }
    Section("Stretch")
    val start = def.startMetres.toFloat()
    val end = def.endMetres.toFloat()
    Stretch(start, end, length.toFloat().coerceAtLeast(1f), "Section from ${Units.distance(def.startMetres)} to ${Units.distance(def.endMetres)}") { r ->
        set(draft.copy(startMetres = r.start.toDouble(), endMetres = r.endInclusive.toDouble()))
    }
    Row(Modifier.fillMaxWidth()) {
        Text(Units.distance(def.startMetres), style = Type.mono, modifier = Modifier.weight(1f))
        Text(Units.distance(def.endMetres), style = Type.mono, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
    if (track.clipped || track.isDefaultGeometry) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (track.clipped) Flag("Clipped at the map edge: may stop short", warn = true)
        if (track.isDefaultGeometry) Flag("Script-generated geometry", warn = true)
    }
    Note("Records with GNSS every ~5 s or 3 m, screen off included. Pause or end from the notification.")
}

@Composable
private fun Choice(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.clip(shape).background(if (selected) Alidade.Ink else Alidade.Tint).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = Type.label.copy(fontSize = 13.sp, color = if (selected) Alidade.Paper else Alidade.Ink))
            Text("  $detail", style = Type.small.copy(color = if (selected) Alidade.Paper.copy(alpha = 0.75f) else Alidade.Ink3))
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
                drawRoundRect(Alidade.Marker, topLeft = Offset(a, 0f), size = Size(b - a, size.height), cornerRadius = r)
            }
        },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}
