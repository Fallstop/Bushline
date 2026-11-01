package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.Nearby
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.Nztm

/** Map tab: what lies under the crosshair, nearby DOC assets, or a selected hut. */
@Composable
fun ColumnScope.ExplorePanel(state: ShellState, pack: InstalledPack?, expanded: Boolean, actions: ShellActions, live: LiveUi = LiveUi()) {
    val hut = pack?.huts?.firstOrNull { it.id == state.selectedHutId }
    if (hut != null) return HutCard(hut, expanded, actions)
    val cam = state.camera
    if (pack == null || cam == null) return Text("Waiting for the map…", style = Type.body)
    val grid = Nztm.forward(cam.target)
    // Judged against the shown basemap's own coverage polygon; unknown coverage is not "inside".
    val imagery = (live.imagery as? ImageryState.Ready)?.pack?.manifest
    val inside = AlidadeStyle.shownCoverage(state.basemap, pack.coverage, imagery)
        .contains(AlidadeStyle.coverageComponent(state.basemap), cam.target)
    val what = if (state.basemap == Basemap.Aerial) "aerial imagery" else "offline pack"
    SummaryButton(
        "Crosshair at NZTM easting ${Units.grid(grid.easting)}, northing ${Units.grid(grid.northing)}. " +
            when (inside) { true -> "Inside the $what."; false -> "Outside the $what."; null -> "Coverage unknown." },
        onClick = { actions.update { it.cycleDetent() } },
    ) {
        Column(Modifier.weight(1f)) {
            Eyebrow("Crosshair · NZTM grid")
            Text("E ${Units.grid(grid.easting)}", style = Type.readout)
            Text("N ${Units.grid(grid.northing)}", style = Type.readout)
        }
        Column(horizontalAlignment = Alignment.End) {
            Eyebrow(if (state.basemap == Basemap.Aerial) "Aerial photos" else "Offline pack")
            Text(when (inside) { true -> "Inside"; false -> "Outside"; null -> "Unknown" },
                style = Type.number.copy(color = if (inside == true) Alidade.Good else Alidade.MarkerInk))
            Text("z ${Units.fixed(cam.zoom, 1)}", style = Type.mono)
        }
    }
    if (!expanded) return
    Fact("Latitude, longitude", Units.latLon(cam.target.lat, cam.target.lon))
    Fact("Elevation", "Not available: this pack has no elevation data")
    live.location.fix?.let { f ->
        val from = Geodesy.distance(cam.target, f.point)
        Fact("You", "${Units.distance(from)} ${Units.degrees(Geodesy.bearing(cam.target, f.point))} from the crosshair" +
            if (live.isFresh(f)) "" else " · last fix ${LiveText.age(live, f)} old")
    }
    Section("Nearby · from crosshair")
    Nearby.around(cam.target, pack.tracks, pack.huts).forEach { n ->
        ListRow(
            n.name, if (n.isHut) "DOC hut or shelter" else "DOC track asset",
            "${Units.distance(n.distance)}  ${Units.degrees(n.bearing)}",
            onClick = { actions.update { if (n.isHut) it.selectHut(n.id) else it.selectTrack(n.id) } },
            leading = { KindMark(n.isHut) },
        )
    }
    Note("Distances are from the crosshair, not from you.")
}

@Composable
private fun ColumnScope.HutCard(hut: DocHut, expanded: Boolean, actions: ShellActions) {
    CardHead(
        eyebrow = hut.kind ?: "DOC hut", title = hut.name,
        trailing = { IconAction(Icons.Close, "Close ${hut.name}", { actions.update { it.selectHut(null) } }) },
    )
    Text(
        listOfNotNull(hut.bunks?.let { "$it bunks" }, hut.facilities.joinToString(", ").ifEmpty { null }, hut.userStatus?.lowercase())
            .joinToString(" · "),
        style = Type.mono,
    )
    ActionRow {
        ActionButton("Show on map", Icons.Frame, onClick = {
            val p = hut.position
            actions.frame(BoundingBox(p.lon - 0.006, p.lat - 0.004, p.lon + 0.006, p.lat + 0.004))
        })
        ActionButton("Details", Icons.Chevron, onClick = { actions.update { it.cycleDetent() } })
    }
    if (!expanded) return
    val g = Nztm.forward(hut.position)
    Section("Details")
    Fact("NZTM grid", "E ${Units.grid(g.easting)}  N ${Units.grid(g.northing)}")
    Fact("Latitude, longitude", Units.latLon(hut.position.lat, hut.position.lon))
    Fact("DOC asset", hut.assetId)
    Fact("Position source", "Centre of the hut's DOC polygon")
    Note("From DOC open data at the pack's acquisition date. Check DOC for current status, bookings and alerts: nothing here is live.")
}

@Composable
fun KindMark(isHut: Boolean) {
    Box(Modifier.size(30.dp).background(Alidade.Tint, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
        Icon(if (isHut) Icons.Hut else Icons.Route, null, tint = if (isHut) Alidade.Ink else Alidade.Marker, modifier = Modifier.size(18.dp))
    }
}
