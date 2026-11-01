package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection

/**
 * Choose one continuous DOC part, a direction and a stretch of it. Parts and separate DOC records
 * are never joined into a longer walk; custom routes across records are a later feature.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.SectionPicker(track: DocTrack, pack: InstalledPack, draft: SectionDraft, expanded: Boolean, actions: ShellActions, live: LiveUi) {
    val set = { d: SectionDraft -> actions.update { it.copy(draft = d) } }
    val length = SectionChoice.partLength(track, draft.partIndex)
    val def = SectionChoice.definition(track, pack.manifest.revision, draft)
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    CardHead(
        eyebrow = "Follow a section", title = track.name,
        leading = { IconAction(Icons.Back, "Back to track details", { actions.update { it.copy(draft = null) } }) },
    )
    Text(
        listOfNotNull(
            if (track.parts.size > 1) "Part ${draft.partIndex + 1} of ${track.parts.size}" else null,
            "from the ${SectionChoice.endName(track, draft.partIndex, draft.direction)}",
            Units.distance(def.endMetres - def.startMetres),
        ).joinToString(" · "),
        style = Type.mono,
    )
    if (busy) Note("End the current recording before starting another.")
    if (live.location.access == LocationAccess.APPROXIMATE) Note("Only approximate location is allowed. Following needs precise location; Start asks for it.")
    ActionRow {
        ActionButton("Start following", Icons.Play, primary = true, onClick = {
            if (!busy) actions.live.startFollowing(def, track.name + if (track.parts.size > 1) " (part ${draft.partIndex + 1})" else "")
        })
        ActionButton("Show", Icons.Frame, onClick = { track.bounds?.let(actions.frame) })
    }
    if (!expanded) return
    if (track.parts.size > 1) {
        Section("Part")
        Text("This DOC record has ${track.parts.size} separate lines. Each is followed on its own; they are not joined.", style = Type.small)
        FlowRow(Modifier.padding(top = 6.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            track.parts.indices.forEach { i ->
                Choice("Part ${i + 1} · ${Units.distance(SectionChoice.partLength(track, i))}", i == draft.partIndex) {
                    set(SectionDraft(track.id, i, draft.direction))
                }
            }
        }
    }
    Section("Direction")
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TravelDirection.entries.forEach { dir ->
            Choice("Start at the ${SectionChoice.endName(track, draft.partIndex, dir)}", dir == draft.direction, Modifier.fillMaxWidth()) {
                set(draft.copy(direction = dir))
            }
        }
    }
    Section("Stretch")
    val start = def.startMetres.toFloat()
    val end = def.endMetres.toFloat()
    RangeSlider(
        value = start..end, valueRange = 0f..length.toFloat().coerceAtLeast(1f),
        onValueChange = { r -> set(draft.copy(startMetres = r.start.toDouble(), endMetres = r.endInclusive.toDouble())) },
        colors = SliderDefaults.colors(thumbColor = Alidade.Ink, activeTrackColor = Alidade.Ink, inactiveTrackColor = Alidade.Line),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Section from ${Units.distance(def.startMetres)} to ${Units.distance(def.endMetres)}" },
    )
    Text("${Units.distance(def.startMetres)} to ${Units.distance(def.endMetres)} along the part, measured from its recorded start", style = Type.small)
    FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (track.clipped) Flag("Clipped at the pack edge: this part may stop short of the real track", warn = true)
        if (track.isDefaultGeometry) Flag("Script-generated geometry", warn = true)
    }
    Section("While following")
    Text(
        "Bushline asks for precise location, then records with GNSS about every 5 s or 3 m, including with the screen off, " +
            "and shows a notification with Pause and End. It never asks for background location. Elevation along this track is unknown.",
        style = Type.body,
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).background(if (selected) Alidade.Tint else Alidade.Paper)
            .border(if (selected) 2.dp else 1.5.dp, if (selected) Alidade.Ink else Alidade.Line, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(label, style = Type.label) }
}
