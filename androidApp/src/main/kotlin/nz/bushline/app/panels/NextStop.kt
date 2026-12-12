package nz.bushline.app.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.isCampsite
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.LineStop
import nz.bushline.shared.tracking.SectionDefinition

/** Exact travel order for the elevation profile and nearest approach to huts. Don't index each slider tick. */
@Composable
internal fun sectionLine(section: SectionDefinition, preview: Boolean = false): List<List<LatLon>>? {
    val result = remember(section) { mutableStateOf<List<List<LatLon>>?>(null) }
    LaunchedEffect(result) {
        if (preview) delay(150)
        result.value = withContext(Dispatchers.Default) { listOf(SectionChoice.line(section)) }
    }
    return result.value
}

@Composable
private fun nextSite(doc: DocSnapshot, line: List<List<LatLon>>, travelled: Double): LineStop<DocHut>? {
    val result = remember(line, doc) { mutableStateOf<List<LineStop<DocHut>>?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { doc.stops.along(line, 400.0) }
    }
    val sites = result.value ?: return null
    val next = sites.binarySearch { if (it.along <= travelled) -1 else 1 }
    return sites.getOrNull(-next - 1)
}

/** Show a named control first. Only offer a DOC site as a pass-by, never a detour or a path to it. */
@Composable
internal fun NextStop(
    section: SectionDefinition, doc: DocSnapshot?, actions: ShellActions, guide: DocGuide?,
    travelled: Double = 0.0, line: List<List<LatLon>>? = null, preview: Boolean = false,
) {
    val point = section.nextPoint(travelled)
    val name: String
    val target: LatLon
    val distance: String
    val detail: String?
    val kind: DocKind?
    val siteAlert: String?
    val alertCount: Int
    if (point != null) {
        name = "Next · ${point.name}"
        target = section.vertices[point.vertex].point
        distance = Units.distance(section.travelledAt(point.metres) - travelled)
        detail = null
        kind = null
        siteAlert = null
        alertCount = 0
    } else {
        if (doc == null) return
        val path = if (preview) sectionLine(section, preview = true) else line
        val site = nextSite(doc, path ?: return, travelled) ?: return
        name = site.place.name
        target = site.place.position
        distance = "${Units.distance(site.along - travelled)} along"
        alertCount = guide?.alerts(site.place.id)?.alerts?.size ?: 0
        siteAlert = site.place.id.takeIf { alertCount > 0 }
        val note = if (siteAlert != null) "Read alerts" else "Check access"
        detail = "${Units.distance(site.offset)} off line · $note"
        kind = if (doc.isCampsite(site.place)) DocKind.Campsite else DocKind.Hut
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("follow-next")
        .clickable(role = Role.Button, onClickLabel = if (siteAlert != null) "Read DOC alerts" else "Show on map") {
            actions.update { s -> siteAlert?.let { s.open(Route.Hut(it), linked = true) } ?: s.copy(detent = Detent.Peek) }
            actions.command(MapCommand.CenterOn(target.lat, target.lon, 15.0))
        }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (kind == null) Mark(Icons.Pin, Alidade.RouteInk) else KindMark(kind, alertCount)
        RowText(name, detail, distance, Modifier.weight(1f).padding(start = 10.dp))
    }
}
