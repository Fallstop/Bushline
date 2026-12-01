package nz.bushline.app.panels

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.MapCamera
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.DocNear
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
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange

/**
 * Home: search, start a plan, and a glance at what you have made. DOC tracks and huts are reference
 * on the map and reachable through search; the list here is yours.
 */
@Composable
fun ColumnScope.HomePage(state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi) {
    val focus = LocalFocusManager.current
    val search = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (state.focusSearch) LaunchedEffect(Unit) { search.requestFocus(); keyboard?.show(); actions.update { it.copy(focusSearch = false) } }
    PeekArea {
        SearchField(
            state.query,
            onQuery = { q -> actions.update { it.copy(query = q, detent = Detent.Full) } },
            onFocus = { actions.update { s -> if (s.detent == Detent.Full) s else s.copy(detent = Detent.Full) } },
            onDone = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp), focus = search,
        )
        // Results take the room while they are read; at a glance the starts stay, even with a search kept.
        if (state.query.isEmpty() || state.detent != Detent.Full) HomeStarts(
            plan = { focus.clearFocus(); actions.update { it.startPlan(PlanDraft()) } },
            record = { focus.clearFocus(); actions.live.recordWalk() },
            library = { focus.clearFocus(); actions.update { it.open(Route.Library) } },
            download = runningFraction(),
        )
    }
    val centre = state.camera?.target
    if (state.query.isNotBlank()) return Results(state.query.trim(), centre, doc, actions, live) { focus.clearFocus() }
    Yours(centre, actions, live)
}

/** A short list of your things around the map and from lately; managing them is the Library's job. */
@Composable
private fun ColumnScope.Yours(centre: LatLon?, actions: ShellActions, live: LiveUi) {
    val all = remember(live.yours, live.walks) { yourItems(live) }
    val near = remember(all, centre) { distances(all, centre) }
    val items = remember(all, near, centre) { withBearings(quickYours(all, near), centre) }
    Section("Yours")
    if (items.isEmpty()) {
        Text("Nothing saved yet. Plan a route, record a walk, or long-press the map to drop a pin.",
            style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
        return
    }
    items.forEachIndexed { i, it -> ItemRow(it, last = i == items.lastIndex && all.size <= items.size) { actions.update { s -> s.open(it.route) }; it.frame(actions) } }
    if (all.size > items.size) Text("All ${all.size} in Library", style = Type.label.copy(color = Alidade.Ink2),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { actions.update { it.open(Route.Library) } }
            .wrapContentHeight().testTag("all-yours"))
}

@Composable
private fun ColumnScope.Results(q: String, centre: LatLon?, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, done: () -> Unit) {
    val coordinate = Exchange.parse(q)
    val all = remember(live.yours, live.walks) { yourItems(live) }
    val mine = withBearings(all.filter { it.title.contains(q, true) }, centre)
    val from = centre ?: MapCamera.MAINLAND.center
    // National DOC has about 140,000 track vertices: too much to measure on the main thread per keystroke.
    val result by produceState<Pair<String, List<DocNear>>?>(null, q, doc, live.guide, from) {
        value = q to withContext(Dispatchers.Default) {
            val walks = live.guide?.let { nz.bushline.app.shell.walksNamed(it.walks, q, from, 30) }.orEmpty()
            (doc?.near(from, Double.MAX_VALUE, 30) { it.contains(q, true) }.orEmpty() + walks).sortedBy { it.distance }.take(30)
        }
    }
    // Results of an earlier query, or none yet, are not shown as "nothing called" this one.
    val searched = result?.first == q || doc == null
    val found = result?.takeIf { it.first == q }?.second.orEmpty()
    if (coordinate != null) {
        Section("Coordinates")
        ListRow("Go to ${Exchange.coordinates(coordinate)}", "Drops a pin there", null, onClick = {
            done(); actions.update { it.open(Route.Pin(coordinate)) }; actions.command(MapCommand.CenterOn(coordinate.lat, coordinate.lon))
        }, leading = { Mark(Icons.Pin, Alidade.MarkerInk) }, divider = false)
    }
    if (mine.isNotEmpty()) {
        Section("Yours")
        mine.forEachIndexed { i, it -> ItemRow(it, i == mine.lastIndex) { done(); actions.update { s -> s.open(it.route) }; it.frame(actions) } }
    }
    if (found.isNotEmpty()) {
        Section("From DOC")
        found.forEachIndexed { i, n ->
            val kind = if (n.kind == DocKind.Walk) live.guide?.ref(n.id)?.difficulty?.let { "Walk · $it" } ?: "Walk" else n.kind.label
            ListRow(n.name, kind, "${Units.distance(n.distance)} ${Geo.compassWord(n.bearing)}", onClick = {
                done()
                actions.update {
                    when (n.kind) { DocKind.Track -> it.selectTrack(n.id); DocKind.Walk -> it.open(Route.DocWalk(n.id)); else -> it.selectHut(n.id) }
                }
                when (n.kind) {
                    DocKind.Track -> doc?.track(n.id)?.bounds?.let(actions.frame)
                    DocKind.Walk -> live.guide?.ref(n.id)?.let { showWalk(it, actions) }
                    else -> actions.command(MapCommand.CenterOn(n.at.lat, n.at.lon))
                }
            }, leading = { KindMark(n.kind) }, divider = i != found.lastIndex)
        }
    }
    if (coordinate == null && mine.isEmpty() && found.isEmpty() && searched) {
        // With no DOC data on the phone, "nothing called" would wrongly say the hut or track does not exist.
        val missing = docMissing(doc)
        if (doc != null || missing != null) {
            Text((missing?.let { "$it " } ?: "Nothing called “$q”. ") + "Coordinates work too: -41.29, 174.78 or an NZTM pair.",
                style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
        }
    }
}

@Composable
private fun ItemRow(item: YourItem, last: Boolean, onClick: () -> Unit) =
    ListRow(item.title, item.detail, item.figure, onClick, leading = { Mark(item.icon, item.ink) }, divider = !last)

@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, onFocus: () -> Unit, onDone: () -> Unit, modifier: Modifier,
                hint: String = "Search or paste coordinates", tag: String = "search", focus: FocusRequester? = null) {
    // A paper window in a hairline, drawn inset so it matches the 44 dp buttons beside it while the field keeps a 48 dp target.
    Row(modifier.heightIn(min = 48.dp).drawBehind {
        val inset = 2.dp.toPx()
        val r = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx())
        val top = androidx.compose.ui.geometry.Offset(0f, inset)
        val box = size.copy(height = size.height - 2 * inset)
        drawRoundRect(Alidade.Paper, topLeft = top, size = box, cornerRadius = r)
        drawRoundRect(Alidade.Ink.copy(alpha = 0.16f), topLeft = top, size = box, cornerRadius = r,
            style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
    }.padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Search, null, tint = Alidade.Ink3, modifier = Modifier.size(19.dp))
        Spacer(Modifier.size(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            // The field already carries the hint as its description; the visible copy is not read twice.
            if (query.isEmpty()) Text(hint, style = Type.body.copy(color = Alidade.Ink3), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {})
            BasicTextField(
                query, onQuery, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
                decorationBox = CenteredField,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                    .testTag(tag).semantics { contentDescription = hint }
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
