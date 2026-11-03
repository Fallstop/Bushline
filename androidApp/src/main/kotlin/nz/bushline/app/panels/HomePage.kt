package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.MapCamera
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.DocNear
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.shell.near
import nz.bushline.app.shell.track
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YoursFilter
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange

/**
 * Home: search, start a plan, and everything you have made. DOC tracks and huts are reference on
 * the map and reachable through search; the list here is yours.
 */
@Composable
fun ColumnScope.HomePage(state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi) {
    val focus = LocalFocusManager.current
    PeekArea {
        Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(
                state.query,
                onQuery = { q -> actions.update { it.copy(query = q, detent = Detent.Full) } },
                onFocus = { actions.update { s -> if (s.detent == Detent.Full) s else s.copy(detent = Detent.Full) } },
                onDone = { focus.clearFocus() },
                modifier = Modifier.weight(1f),
            )
            RoundIcon(Icons.Route, "Plan a route", { focus.clearFocus(); actions.update { it.startPlan(PlanDraft()) } },
                Modifier.padding(start = 2.dp).testTag("plan"), primary = true)
            RoundIcon(Icons.Menu, "Library", { focus.clearFocus(); actions.update { it.open(Route.Library) } })
        }
    }
    val centre = state.camera?.target
    if (state.query.isNotBlank()) return Results(state.query.trim(), centre, doc, actions, live) { focus.clearFocus() }
    Yours(state, centre, actions, live)
}

@Composable
private fun ColumnScope.Yours(state: ShellState, centre: LatLon?, actions: ShellActions, live: LiveUi) {
    val y = live.yours
    val counts = mapOf(
        YoursFilter.All to y.routes.size + y.places.size + live.walks.size,
        YoursFilter.Routes to y.routes.size, YoursFilter.Places to y.places.size, YoursFilter.Recordings to live.walks.size,
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        YoursFilter.entries.forEach { f ->
            FilterChip("${f.label} ${counts[f] ?: 0}", f == state.filter) { actions.update { it.copy(filter = f) } }
        }
    }
    val items = yourItems(state.filter, live, centre)
    if (items.isEmpty()) {
        Text(
            when (state.filter) {
                YoursFilter.Routes -> "Tap + to plan a route: tap the map to add points."
                YoursFilter.Places -> "Long-press the map to drop a pin, then save it."
                YoursFilter.Recordings -> "Walks you record appear here."
                YoursFilter.All -> "Nothing saved yet. Plan a route with +, or long-press the map to keep a place."
            },
            style = Type.meta, modifier = Modifier.padding(vertical = 18.dp),
        )
        return
    }
    items.forEachIndexed { i, it -> ItemRow(it, last = i == items.lastIndex) { actions.update { s -> s.open(it.route) }; it.frame(actions) } }
}

@Composable
private fun ColumnScope.Results(q: String, centre: LatLon?, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, done: () -> Unit) {
    val coordinate = Exchange.parse(q)
    val mine = yourItems(YoursFilter.All, live, centre).filter { it.title.contains(q, true) }
    val from = centre ?: MapCamera.MAINLAND.center
    // National DOC has about 140,000 track vertices: too much to measure on the main thread per keystroke.
    val result by produceState<Pair<String, List<DocNear>>?>(null, q, doc, from) {
        value = q to withContext(Dispatchers.Default) { doc?.near(from, Double.MAX_VALUE, 30) { it.contains(q, true) }.orEmpty() }
    }
    // Results of an earlier query, or none yet, are not shown as "nothing called" this one.
    val searched = result?.first == q || doc == null
    val found = result?.takeIf { it.first == q }?.second.orEmpty()
    if (coordinate != null) {
        Section("Coordinates")
        ListRow("Go to ${Exchange.coordinates(coordinate)}", "Drops a pin there", null, onClick = {
            done(); actions.update { it.open(Route.Pin(coordinate)) }; actions.command(MapCommand.CenterOn(coordinate.lat, coordinate.lon))
        }, leading = { Mark(Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk) }, divider = false)
    }
    if (mine.isNotEmpty()) {
        Section("Yours")
        mine.forEachIndexed { i, it -> ItemRow(it, i == mine.lastIndex) { done(); actions.update { s -> s.open(it.route) }; it.frame(actions) } }
    }
    if (found.isNotEmpty()) {
        Section("DOC tracks, huts and campsites")
        found.forEachIndexed { i, n ->
            ListRow(n.name, n.kind.label, "${Units.distance(n.distance)} ${Geo.compassWord(n.bearing)}", onClick = {
                done()
                actions.update { if (n.kind == DocKind.Track) it.selectTrack(n.id) else it.selectHut(n.id) }
                if (n.kind != DocKind.Track) actions.command(MapCommand.CenterOn(n.at.lat, n.at.lon))
                else doc?.track(n.id)?.bounds?.let(actions.frame)
            }, leading = { KindMark(n.kind) }, divider = i != found.lastIndex)
        }
    }
    if (coordinate == null && mine.isEmpty() && found.isEmpty() && searched) {
        // With no DOC data on the phone, "nothing called" would wrongly say the hut or track does not exist.
        val text = if (doc == null) "DOC tracks and huts aren't on this phone yet; they arrive with the map. Coordinates work: -41.29, 174.78 or an NZTM pair."
            else "Nothing called “$q”. Coordinates work too: -41.29, 174.78 or an NZTM pair."
        Text(text, style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
    }
}

@Composable
private fun ItemRow(item: YourItem, last: Boolean, onClick: () -> Unit) =
    ListRow(item.title, item.detail, item.figure, onClick, leading = { Mark(item.icon, item.tint, item.ink) }, divider = !last)

@Composable
fun Mark(icon: ImageVector, tint: Color, ink: Color) {
    Box(Modifier.size(32.dp).background(tint, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = ink, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun FilterChip(label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).selectable(on, role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = Type.label.copy(fontSize = 13.sp, color = if (on) Alidade.Paper else Alidade.Ink2),
            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Alidade.Ink else Alidade.Tint).padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onFocus: () -> Unit, onDone: () -> Unit, modifier: Modifier) {
    // Drawn inset so the pill matches the 44 dp buttons beside it while the field keeps a 48 dp target.
    Row(modifier.heightIn(min = 48.dp).drawBehind {
        val inset = 2.dp.toPx()
        drawRoundRect(Alidade.Tint, topLeft = androidx.compose.ui.geometry.Offset(0f, inset),
            size = size.copy(height = size.height - 2 * inset), cornerRadius = androidx.compose.ui.geometry.CornerRadius((size.height - 2 * inset) / 2))
    }.padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Search, null, tint = Alidade.Ink3, modifier = Modifier.size(19.dp))
        Spacer(Modifier.size(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text("Search or paste coordinates", style = Type.body.copy(color = Alidade.Ink3), maxLines = 1)
            BasicTextField(
                query, onQuery, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
                decorationBox = CenteredField,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("search").semantics { contentDescription = "Search or paste coordinates" }
                    .onFocusChanged { if (it.isFocused) onFocus() },
            )
        }
        if (query.isNotEmpty()) RoundIcon(Icons.Close, "Clear search", { onQuery("") }, plain = true)
    }
}

/** Eight-point compass words for "1.2 km NE" style distances. */
object Geo {
    fun compassWord(bearing: Double): String =
        listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((bearing % 360) + 360) % 360 / 45.0).let { kotlin.math.round(it).toInt() } % 8]

    fun away(from: LatLon?, to: LatLon): String? = from?.let { "${Units.distance(Geodesy.distance(it, to))} ${compassWord(Geodesy.bearing(it, to))}" }
}
