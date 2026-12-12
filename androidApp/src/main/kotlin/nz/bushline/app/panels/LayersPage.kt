package nz.bushline.app.panels

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import nz.bushline.app.map.PreviewRenderer
import nz.bushline.app.map.rememberPreviewRenderer
import nz.bushline.app.map.BasemapPreview
import nz.bushline.app.map.MapCredits
import nz.bushline.app.map.MapView
import nz.bushline.app.map.ReleaseSources
import nz.bushline.app.map.TopoCredit
import nz.bushline.app.map.TopoEdition
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.map.view
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.Overlays
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.plan.UserLayer

/** Basemap previews of the current view, DOC data on or off, and layers the user brought. */
@Composable
fun ColumnScope.LayersPage(state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val previews = rememberPreviewRenderer()
    val view = state.camera?.view()
    val note = remember(live.release, live.topo, state.basemap, view) { basemapNote(live.release, state.basemap, view, live.topo) }
    Column(Modifier.semantics { paneTitle = "Map layers" }.testTag("layers")) {
        PeekArea {
            Header("Map layers", null, nav, action = {
                val key = { actions.update { it.open(Route.MapKey, if (it.detent == Detent.Full) Detent.Full else Detent.Half) } }
                if (largeText()) RoundIcon(Icons.Map, "Map key", key)
                else ActionButton("Map key", Icons.Map, key)
            })
            Row(Modifier.fillMaxWidth().padding(top = 4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Basemap.entries.forEach { b ->
                    BaseTile(b, b == state.basemap, true, state, previews, Modifier.weight(1f)) { actions.update { it.copy(basemap = b) } }
                }
            }
            Text(note, style = Type.small.copy(color = Alidade.Ink2), maxLines = if (largeText()) 4 else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp).testTag("layer-facts"))
        }
        NavRow(Icons.Download, "Offline maps", "Download areas and check routing") { actions.update { it.open(Route.Offline) } }
        Section("On the map")
        docMissing(live.doc)?.let { Note(it) }
        Toggle("DOC tracks", state.overlays.docTracksOn(state.basemap), detail = docTracksDetail(state.overlays, state.basemap)) { v ->
            actions.update { it.copy(overlays = it.overlays.copy(docTracks = v)) }
        }
        Toggle("Huts", state.overlays.huts) { v -> actions.update { it.copy(overlays = it.overlays.copy(huts = v)) } }
        Toggle("Campsites", state.overlays.campsites) { v -> actions.update { it.copy(overlays = it.overlays.copy(campsites = v)) } }
        HillshadeToggle(state, live, actions)
        Section("Your layers")
        live.yours.layers.forEach { l -> UserLayerRow(l, actions) }
        if (live.yours.layers.isNotEmpty()) NavRow(Icons.Edit, "Manage your layers", "Rename or delete them") { actions.update { it.open(Route.YourLayers) } }
        NavRow(Icons.Plus, "Add a layer", "An online map, or a picture of a map") { actions.update { it.open(Route.AddLayer) } }
    }
}

@Composable
private fun BaseTile(b: Basemap, on: Boolean, enabled: Boolean, state: ShellState, previews: PreviewRenderer, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.clip(shape).selectable(on, enabled = enabled, role = Role.RadioButton, onClick = onClick).alpha(if (enabled) 1f else 0.45f)) {
        BasemapPreview(b, state.camera, 112, 72, previews, relief = state.overlays.hillshade, modifier =
            Modifier.fillMaxWidth().height(72.dp).clip(shape).border(if (on) 2.5.dp else 1.dp, if (on) Alidade.Ink else Alidade.Line, shape))
        Text(b.label, style = Type.label.copy(color = if (on) Alidade.Ink else Alidade.Ink2), modifier = Modifier.padding(top = 5.dp, bottom = 2.dp, start = 2.dp))
    }
}

@Composable
private fun UserLayerRow(l: UserLayer, actions: ShellActions) {
    val put = actions.live.yours.putLayer
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(if (l.kind == UserLayer.Kind.IMAGE) Icons.Image else Icons.Layers, Alidade.Ink)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(l.name, style = Type.label, maxLines = 1)
            Text(if (l.kind == UserLayer.Kind.IMAGE) "Picture on this phone" else "Online map · needs signal", style = Type.small)
        }
        Switch(l.visible, onCheckedChange = { put(l.copy(visible = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink),
            modifier = Modifier.scale(0.82f).semantics { contentDescription = "Show ${l.name}" })
    }
    if (l.visible) ThinSlider(l.opacity, { put(l.copy(opacity = it)) }, 0.15f..1f, "${l.name} opacity", Modifier.fillMaxWidth().padding(start = 44.dp))
    HorizontalDivider(color = Alidade.Line2)
}

@Composable
internal fun Toggle(title: String, on: Boolean, last: Boolean = false, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = if (detail != null) 6.dp else 0.dp)) {
            Text(title, style = Type.label)
            detail?.let { Text(it, style = Type.small) }
        }
        Switch(checked = on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink), modifier = Modifier.scale(0.82f))
    }
    if (!last) HorizontalDivider(color = Alidade.Line2)
}

/** Why DOC's lines are on or off here: the basemap's default until a choice is made, which then holds everywhere. */
fun docTracksDetail(overlays: Overlays, basemap: Basemap): String = when (overlays.docTracks) {
    true -> "Shown on every map, as you chose"
    false -> "Hidden on every map, as you chose. Search still finds them"
    null -> when (basemap) {
        Basemap.Topo -> "Off on Topo, which prints the tracks itself. Search still finds them"
        Basemap.Aerial -> "On over aerial photos, which have no lines of their own"
        Basemap.Vector -> "DOC's own lines, with closed tracks faded"
    }
}

/**
 * One plain line on what the chosen basemap shows here. Survey names, resolutions and cell counts
 * are on About Bushline, which lists every source.
 */
fun basemapNote(release: VerifiedRelease?, basemap: Basemap, view: MapView?, topo: List<TopoEdition> = emptyList()): String {
    // Topo comes from its own packs, so it can be on the phone before a release is.
    if (release == null && basemap != Basemap.Topo) return "The map isn't on this phone yet."
    fun here(id: String) = MapCredits.index(release, id)?.let { i -> view?.let { ReleaseSources.inView(i, it.bounds, it.zoom) } ?: ReleaseSources.of(i.layer) }
    return when (basemap) {
        Basemap.Topo -> when {
            !TopoCredit.drawn(topo) -> "Topo isn't on this phone yet; OpenStreetMap shows instead."
            topo.any { it.scale == TopoEdition.Scale.Topo250 } -> "LINZ Topo50, the 1:50,000 maps of New Zealand, with Topo250 when zoomed out."
            else -> "LINZ Topo50, the 1:50,000 maps of New Zealand."
        }
        Basemap.Vector -> "OpenStreetMap: roads, paths, buildings and place names, drawn by Bushline."
        Basemap.Aerial -> {
            val photos = if (MapCredits.index(release, "aerial") == null) emptyList() else here("aerial")
            // One span over every survey in view: when the photos were taken is what matters, not how many flights.
            val taken = photos?.firstOrNull()?.copy(
                captureStart = photos.mapNotNull { it.captureStart ?: it.captureEnd }.minOrNull(),
                captureEnd = photos.mapNotNull { it.captureEnd ?: it.captureStart }.maxOrNull(),
            )?.let { MapCredits.captured(it) }
            when {
                photos == null -> "Aerial photos start as you zoom in; satellite images show until then."
                photos.isEmpty() -> "No aerial photos here yet, so satellite images show instead."
                taken == null -> "Aerial photos from LINZ."
                else -> "Aerial photos taken $taken."
            }
        }
    }
}
