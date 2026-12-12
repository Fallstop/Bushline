package nz.bushline.app.panels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.LayerCredit
import nz.bushline.app.map.MapCredits
import nz.bushline.app.map.SourceInfo
import nz.bushline.app.map.TopoCredit
import nz.bushline.app.map.TopoEdition
import nz.bushline.app.map.view
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every map source: the vector Topo packs, and each release layer read from its metadata with the ones drawing the view spelt out. */
@Composable
fun ColumnScope.MapSources(state: ShellState, live: LiveUi) {
    val release = live.release
    release?.let { r ->
        val day = runCatching { DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(Instant.parse(r.release.published).atZone(ZoneId.of("Pacific/Auckland"))) }
        Text("Map release ${r.release.id}" + (day.getOrNull()?.let { " · published $it" } ?: ""), style = Type.meta)
    }
    val topoFirst = state.basemap == Basemap.Topo
    if (topoFirst) TopoBlock(live.topo)
    if (release == null) {
        Section("New Zealand overview")
        Text("Protomaps basemap · © OpenStreetMap contributors · Natural Earth", style = Type.body)
        Text("31 October 2026 · Country-scale tiles included with Bushline. ODbL 1.0 · openstreetmap.org/copyright", style = Type.small)
    } else MapCredits.credits(release, state.basemap, state.camera?.view(), state.overlays.hillshade).forEach { LayerBlock(it) }
    if (!topoFirst) TopoBlock(live.topo)
    live.places?.let { catalog ->
        Section("NZ Gazetteer place names")
        Text(catalog.attribution, style = Type.body.copy(color = Alidade.Ink))
    }
    live.doc?.let { doc ->
        Section("DOC tracks, huts and campsites")
        Text(doc.attribution, style = Type.body.copy(color = Alidade.Ink))
        DocSource(doc)
    }
    live.guide?.let { g ->
        Section("DOC guide: descriptions, alerts and photos")
        Text(g.attribution, style = Type.body.copy(color = Alidade.Ink))
        GuideAsOf(g)
    }
}

@Composable
private fun LayerBlock(c: LayerCredit) {
    Section(c.name)
    Text(c.attribution, style = Type.body.copy(color = Alidade.Ink))
    if (c.inView.isNotEmpty() && c.inView.size < c.total) Text("In view", style = Type.meta, modifier = Modifier.padding(top = 10.dp))
    c.inView.forEachIndexed { i, s -> SourceRow(s, divider = i != c.inView.lastIndex) }
    val rest = c.total - c.inView.size
    val noun = if (rest == 1) "source" else "sources"
    val where = when {
        c.inView.isNotEmpty() -> "$rest more $noun elsewhere"
        c.drawn -> "$rest $noun, none in view"
        else -> "$rest $noun"
    }
    if (rest > 0) Note(where + " · " + c.licences.joinToString(", "))
}

/** The vector Topo basemap, which is drawn from packs rather than release tiles, so it has no sources in view. */
@Composable
private fun TopoBlock(editions: List<TopoEdition>) {
    if (editions.isEmpty()) return
    Section("Topo")
    Text(TopoCredit.LICENSOR, style = Type.body.copy(color = Alidade.Ink))
    editions.forEachIndexed { i, e ->
        Column(Modifier.padding(vertical = 8.dp)) {
            Text("${e.scale.title} · ${e.scale.ratio}", style = Type.label)
            val facts = listOfNotNull("Not the Chatham Islands".takeIf { e.scale == TopoEdition.Scale.Topo50 }, e.drawn?.let { "Drawn $it" })
            if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = Type.small)
        }
        if (i != editions.lastIndex) HorizontalDivider(color = Alidade.Line2)
    }
    Text(TopoCredit.LICENCE + " · " + TopoCredit.LICENCE_URL, style = Type.mono)
    Text("Changes: ${TopoCredit.CHANGES}", style = Type.small, modifier = Modifier.padding(top = 2.dp))
}

@Composable
private fun SourceRow(s: SourceInfo, divider: Boolean) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(s.title.ifBlank { s.id }, style = Type.label)
        val who = (s.licensors + s.producers.filter { it !in s.licensors }).distinct()
        if (who.isNotEmpty()) Text(who.joinToString(", "), style = Type.small)
        val facts = listOfNotNull(
            MapCredits.captured(s)?.let { "Captured $it" },
            s.resolutionMetres?.let { "${MapCredits.resolution(it)} source" },
            s.edition?.let { "Edition $it" },
            s.sourceDate?.take(10)?.let { "Data of $it" }.takeIf { s.captureStart == null },
        )
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = Type.small)
        Text(MapCredits.licence(s.licence) + " · " + s.licenceUrl, style = Type.mono)
        s.changes?.let { Text("Changes: $it", style = Type.small, modifier = Modifier.padding(top = 2.dp)) }
    }
    if (divider) HorizontalDivider(color = Alidade.Line2)
}
