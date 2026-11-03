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
import nz.bushline.app.map.view
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every source in the map release, read from its metadata, with the ones drawing the view spelt out. */
@Composable
fun ColumnScope.CreditsPanel(state: ShellState, live: LiveUi, nav: PageNav) {
    val release = live.release
    PeekArea {
        Header("Sources & licences", release?.let { r ->
            val day = runCatching { DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(Instant.parse(r.release.published).atZone(ZoneId.of("Pacific/Auckland"))) }
            "Map release ${r.release.id}" + (day.getOrNull()?.let { " · $it" } ?: "")
        }, nav)
    }
    if (release == null) Note("No map release is on this phone, so there are no map sources to credit yet.")
    else MapCredits.credits(release, state.basemap, state.camera?.view(), state.overlays.hillshade).forEach { LayerBlock(it) }
    live.doc?.let { doc ->
        Section("DOC tracks, huts and campsites")
        Text(doc.attribution, style = Type.body.copy(color = Alidade.Ink))
        DocSource(doc)
    }
    Credit("Map labels", "Noto Sans © The Noto Project Authors", "SIL Open Font License 1.1")
    Credit("Renderer", "MapLibre Native for Android 13.7.1", "BSD 2-Clause")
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

@Composable
private fun Credit(title: String, who: String, licence: String) {
    Section(title)
    Text(who, style = Type.label)
    Text(licence, style = Type.mono)
}
