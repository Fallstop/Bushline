package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.panels.IconAction
import nz.bushline.app.panels.PanelTitle
import nz.bushline.app.panels.Section
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.geo.BoundingBox

private data class BaseOption(val basemap: Basemap, val name: String, val detail: String, val swatch: Brush, val enabled: Boolean = true)

private fun bases(imagery: ImageryState) = listOf(
    BaseOption(Basemap.Topo, "Topo50", "LINZ BP25 · z11–15", SolidColor(Color(0xFFD4892F))),
    BaseOption(Basemap.Vector, "OSM vector", "Protomaps v4 · z0–14", SolidColor(Color(0xFF245E94))),
    BaseOption(Basemap.Aerial, "Aerial", AerialText.card(imagery), aerialSwatch(imagery), enabled = imagery is ImageryState.Ready),
)

/**
 * Layer picker. The header stays put so Close is always reachable; the body scrolls when the
 * caller bounds the height (short or landscape windows).
 */
@Composable
fun LayersPanel(
    basemap: Basemap, overlays: Overlays, onBasemap: (Basemap) -> Unit, onOverlays: (Overlays) -> Unit, onClose: () -> Unit,
    modifier: Modifier = Modifier, trackCount: Int? = null, hutNames: List<String>? = null,
    imagery: ImageryState = ImageryState.NotIncluded, onShowImagery: (BoundingBox) -> Unit = {},
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.fillMaxWidth().glass(shape).background(Alidade.Plate, shape).testTag("layers")
            .semantics { paneTitle = "Map layers" },
    ) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            PanelTitle("Map layers", Modifier.weight(1f))
            IconAction(Icons.Close, "Close layers", onClose)
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 6.dp, bottom = 12.dp),
        ) {
            Row(Modifier.selectableGroup().padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                bases(imagery).forEach { b ->
                    val on = b.basemap == basemap
                    Column(
                        Modifier.weight(1f).heightIn(min = 72.dp).clip(RoundedCornerShape(13.dp)).background(Alidade.Paper)
                            .border(if (on) 2.dp else 1.5.dp, if (on) Alidade.Ink else Alidade.Line, RoundedCornerShape(13.dp))
                            .selectable(on, enabled = b.enabled, role = Role.RadioButton) { onBasemap(b.basemap) }
                            .alpha(if (b.enabled) 1f else 0.55f).padding(10.dp),
                    ) {
                        Box(Modifier.size(22.dp, 6.dp).background(b.swatch, RoundedCornerShape(3.dp)))
                        Spacer(Modifier.height(6.dp))
                        Text(b.name, style = Type.label)
                        Text(b.detail, style = Type.small)
                    }
                }
            }
            AerialLegend(imagery, selected = basemap == Basemap.Aerial, onShow = onShowImagery)
            Section("Overlays")
            Toggle("DOC tracks", trackCount?.let { "$it track assets · clipped to the pack" } ?: "From the offline pack", overlays.docTracks) {
                onOverlays(overlays.copy(docTracks = it))
            }
            Toggle("DOC huts & shelters", hutNames?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "From the offline pack", overlays.huts) {
                onOverlays(overlays.copy(huts = it))
            }
            Toggle("Pack coverage", "Dims the map outside the area the shown basemap covers", overlays.coverage) { onOverlays(overlays.copy(coverage = it)) }
            Text(
                "3D terrain is not available: MapLibre Native 13.7.1 for Android has no terrain renderer, and this pack has no elevation data.",
                style = Type.small, modifier = Modifier.padding(top = 10.dp, end = 8.dp),
            )
        }
    }
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, role = Role.Switch, onValueChange = onChange).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { Text(title, style = Type.label); Text(detail, style = Type.small) }
        Switch(checked = on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink))
    }
    HorizontalDivider(color = Alidade.Line2)
}
