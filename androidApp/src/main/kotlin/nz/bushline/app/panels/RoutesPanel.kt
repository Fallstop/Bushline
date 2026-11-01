package nz.bushline.app.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.format.Units
import nz.bushline.shared.route.ElevationProfile

/** Routes tab: the pack's DOC track assets. They are independent records, not curated hikes. */
@Composable
fun ColumnScope.RoutesPanel(state: ShellState, pack: InstalledPack?, expanded: Boolean, actions: ShellActions, live: LiveUi = LiveUi()) {
    if (pack == null) return Text("No offline pack is loaded, so there are no tracks to list.", style = Type.body)
    val track = pack.tracks.firstOrNull { it.id == state.selectedTrackId }
    val draft = state.draft?.takeIf { it.trackId == track?.id && it.partIndex in track.parts.indices }
    if (track != null && draft != null) return SectionPicker(track, pack, draft, expanded, actions, live)
    if (track != null) return TrackDetail(track, expanded, actions)
    CardHead(eyebrow = "DOC track assets · ${pack.tracks.size}", title = "Tracks in this pack")
    Text("Separate DOC records clipped to the pack, not joined into hikes. The full Coast Track is not included.", style = Type.small)
    if (!expanded) return
    Spacer(Modifier.height(4.dp))
    pack.tracks.forEach { t ->
        ListRow(
            t.name, listOfNotNull(t.category, if (t.clipped) "clipped at pack edge" else null).joinToString(" · "),
            Units.distance(t.lengthMeters),
            onClick = { actions.update { it.selectTrack(t.id) }; actions.frame(t.bounds ?: pack.manifest.bounds) },
            leading = { KindMark(false) },
        )
    }
}

@Composable
private fun ColumnScope.TrackDetail(t: DocTrack, expanded: Boolean, actions: ShellActions) {
    CardHead(
        eyebrow = t.category ?: "DOC track", title = t.name,
        leading = { IconAction(Icons.Back, "Back to tracks", { actions.update { it.selectTrack(null) } }) },
    )
    Text(
        listOf(Units.distance(t.lengthMeters), "${t.parts.size} part${if (t.parts.size == 1) "" else "s"}", t.userStatus?.lowercase() ?: "status unknown")
            .joinToString(" · "),
        style = Type.mono,
    )
    ActionRow {
        ActionButton("Follow", Icons.Play, primary = true, onClick = {
            actions.update { it.copy(draft = SectionDraft(t.id), detent = Detent.Half) }
            t.bounds?.let(actions.frame)
        })
        ActionButton("Show", Icons.Frame, onClick = { t.bounds?.let(actions.frame) })
        ActionButton("Details", Icons.Chevron, onClick = { actions.update { it.cycleDetent() } })
    }
    if (!expanded) return
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (t.isDefaultGeometry) Flag("Script-generated geometry", warn = true)
        if (t.clipped) Flag("Clipped at pack edge", warn = true)
        if (t.parts.size > 1) Flag("Parts not joined")
    }
    Section("Elevation")
    val profile = t.parts.singleOrNull()?.let { ElevationProfile.from(it) }
    if (profile != null) ProfileChart(profile)
    else Text("No elevation profile: DOC track geometry carries no heights and this pack has no elevation model yet.", style = Type.body)
    Section("DOC record")
    Fact("Length", "${Units.distance(t.lengthMeters)} measured on this geometry")
    Fact("Status", t.userStatus ?: "Not given")
    t.first("PUBLIC_USE")?.let { Fact("Public use", it) }
    Fact("Geometry quality", t.qualityNote ?: "Not given")
    Fact("DOC asset", t.assetId)
    Note("Follow picks one continuous part of this record; separate DOC records are never joined into a longer walk. " +
        "Check DOC for track status before you go.")
}
