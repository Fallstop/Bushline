package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import nz.bushline.app.shell.Detent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.ListView
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.gpx.GpxLine
import nz.bushline.shared.gpx.ImportDraft

private const val PICK_ROWS = 12

/**
 * A GPX file on its way into Yours: what is in it, framed on the map in route ink, and a choice of
 * what to keep. Nothing is written until Save.
 */
@Composable
fun ColumnScope.ImportPage(id: String, state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val sessions by GpxInbox.sessions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pick = gpxPicker(replacing = id)
    val s = sessions[id] ?: return PeekArea { Header("Import closed", "Open the file again to import it", nav, kicker = "GPX file") }
    val d = s.draft
    val c = s.choice
    val discard = { GpxInbox.discard(id); nav.back() }
    if (d == null || c == null) return PeekArea {
        Header("Reading file…", null, nav, kicker = "GPX file")
        ActionRow { ActionButton("Discard", null, onClick = discard) }
    }
    if (d.lines.isEmpty() && d.places.isEmpty()) return Unreadable(d, nav, pick, discard)
    // On a cold start the map reports its first camera only once it is ready to be moved.
    val mapReady = state.camera != null
    LaunchedEffect(id, mapReady) { if (mapReady) show(d, actions) }
    val sum = remember(d, c.lines, c.places) { d.summary(c) }
    val closed = remember(d, c.lines) {
        d.lines.any { it.index in c.lines && it.line.runs.values.any { runs -> runs.any { r -> r.closed } } }
    }
    val saved = remember(d, live.yours) { d.alreadySaved(live.yours) }
    val one = d.savesOneRoute(c)
    PeekArea {
        Header(if (one) d.name(c) else d.suggestedName, ImportText.summary(sum), nav,
            kicker = if (d.files.size > 1) "${d.files.size} GPX files" else "GPX file")
        if (closed) Trackless("Section marked closed in GPX")
        ActionRow {
            if (!sum.empty) ActionButton(if (s.saving) "Saving…" else "Save", Icons.Check, primary = true, onClick = {
                GpxInbox.save(context, id) { saved -> saved?.let { done -> actions.update { it.afterImport(id, done) } } }
            })
            if (!s.saving) ActionButton("Discard", null, onClick = discard)
            RoundIcon(Icons.Frame, "Show it all on the map", { show(d, actions) })
        }
        s.problem?.let { Text(it, style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 6.dp)) }
        if (sum.empty) Note("Choose at least one thing to keep.")
    }
    if (one) {
        Section("Name")
        NameInput(if (c.named) c.name else d.name(c)) { v -> GpxInbox.choose(id) { it.copy(name = v, named = true) } }
    }
    if (d.lines.isNotEmpty()) Lines(id, d, c, saved.lines, actions)
    if (d.places.isNotEmpty()) Places(id, d, c, saved.places, actions)
    if (d.failed.isNotEmpty()) {
        Section("Couldn't read")
        d.failed.forEach { (f, p) -> Fact(f.name ?: "File", p.message) }
    }
    Section(if (d.files.size > 1) "From the files" else "From the file")
    Fact(if (d.files.size > 1) "Files" else "File", d.files.joinToString("\n") { "${it.name ?: "Not named"} · ${Units.bytes(it.bytes)}" })
    if (d.creators.isNotEmpty()) Fact("Made with", d.creators.joinToString(", "))
    if (sum.lines > 0) Fact("Heights", ImportText.heights(sum.heights))
    sum.start?.let { Fact("Recorded", ImportText.recorded(it, sum.end ?: it)) }
    if (d.leftOut.any) Fact("Left out", ImportText.leftOut(d.leftOut))
    if (sum.lines > 0) Note("Lines are kept exactly as in the file, not moved onto tracks. Check them against the map.")
    if (d.lines.any { it.index in c.lines && it.line.segments.size > 1 } || (c.join && c.lines.size > 1))
        Note("Gaps stay empty on the map and don’t count towards the distance.")
    if (sum.start != null) Note("The recorded times are kept with the route. Walks lists only walks recorded in Bushline.")
}

@Composable
private fun Lines(id: String, d: ImportDraft, c: ImportDraft.Choice, saved: Set<Int>, actions: ShellActions) {
    val kinds = d.lines.map { it.line.kind }.toSet()
    Section(when (kinds) { setOf(GpxLine.Kind.TRACK) -> "Tracks"; setOf(GpxLine.Kind.ROUTE) -> "Routes"; else -> "Tracks and routes" })
    Picks(id, d, c, actions, places = false) { index, divider ->
        val item = d.lines[index]
        val detail = listOfNotNull(
            if (item.line.kind == GpxLine.Kind.TRACK) "Track" else "Route",
            item.line.segments.size.takeIf { it > 1 }?.let { "$it parts" },
            item.heights?.let { "${Units.number(it.min)}–${Units.number(it.max)} m" },
            item.start?.let { Formats.day(it) },
            if (item.index in saved) "already saved" else null,
        ).joinToString(" · ")
        PickRow(item.name, detail, Units.distance(item.length), Icons.Route, Alidade.Tint, Alidade.Ink, tick(item.index in c.lines), onToggle = {
            GpxInbox.choose(id) { it.copy(lines = it.lines.toggle(item.index)) }
        }, divider = divider || c.lines.size >= 2)
    }
    if (c.lines.size >= 2) PickRow("Join into one route", "In file order, keeping breaks between pieces", null, Icons.Swap,
        Alidade.Tint, Alidade.Ink, tick(c.join), onToggle = { GpxInbox.choose(id) { it.copy(join = !it.join) } }, divider = false)
}

@Composable
private fun Places(id: String, d: ImportDraft, c: ImportDraft.Choice, saved: Set<Int>, actions: ShellActions) {
    Section("Places")
    Picks(id, d, c, actions, places = true) { index, divider ->
        val p = d.places[index]
        val detail = listOfNotNull(
            if (p.routePoint) "Route point" else null,
            if (p.index in saved) "already saved" else null,
            p.point.at.ele?.let { "${Units.number(it)} m" },
            grid(p.point.at.latLon),
        ).joinToString(" · ")
        PickRow(p.name, detail, null, Icons.Pin, Alidade.MarkerTint, Alidade.MarkerInk, tick(p.index in c.places), onToggle = {
            GpxInbox.choose(id) { it.copy(places = it.places.toggle(p.index)) }
        }, divider = divider)
    }
}

/** A bounded number of Compose rows even for a file with thousands of waypoints. The
 * group checkbox always acts on every match, including the pages outside the viewport. */
@Composable
private fun Picks(
    id: String, draft: ImportDraft, choice: ImportDraft.Choice, actions: ShellActions, places: Boolean,
    row: @Composable (index: Int, divider: Boolean) -> Unit,
) {
    val size = if (places) draft.places.size else draft.lines.size
    val chosen = if (places) choice.places else choice.lines
    val label = if (places) "places" else "lines"
    var query by rememberSaveable(id, places) { mutableStateOf("") }
    var page by rememberSaveable(id, places) { mutableIntStateOf(0) }
    val results = remember(draft, places, query) { draft.filter(places, query) }
    if (size > PICK_ROWS) {
        val focus = LocalFocusManager.current
        SearchField(query, { query = it; page = 0 },
            onFocus = { actions.update { it.copy(detent = Detent.Full) } }, onDone = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth(), hint = "Search $label", tag = "gpx-$label")
    }
    if (results.isEmpty()) {
        Note("No matching $label.")
        return
    }
    if (results.size > 1) {
        val count = remember(results, chosen) { results.count { it in chosen } }
        val all = when (count) { 0 -> ToggleableState.Off; results.size -> ToggleableState.On; else -> ToggleableState.Indeterminate }
        val what = if (query.isBlank()) label else "matching $label"
        PickRow("All ${Units.number(results.size.toDouble())} $what", "${Units.number(count.toDouble())} chosen", null,
            if (places) Icons.Pin else Icons.Route, if (places) Alidade.MarkerTint else Alidade.Tint,
            if (places) Alidade.MarkerInk else Alidade.Ink, all, onToggle = {
                GpxInbox.choose(id) {
                    val old = if (places) it.places else it.lines
                    val next = if (all == ToggleableState.On) old - results.toSet() else old + results
                    if (places) it.copy(places = next) else it.copy(lines = next)
                }
            })
    }
    val from = page.coerceIn(0, results.lastIndex / PICK_ROWS) * PICK_ROWS
    val end = minOf(from + PICK_ROWS, results.size)
    if (results.size > PICK_ROWS) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${from + 1}–$end of ${Units.number(results.size.toDouble())}", style = Type.label, modifier = Modifier.weight(1f))
        if (from > 0) RoundIcon(Icons.Back, "Previous $label", { page-- })
        if (end < results.size) RoundIcon(Icons.Next, "Next $label", { page++ })
    }
    for (i in from until end) row(results[i], i < end - 1)
}

@Composable
private fun ColumnScope.Unreadable(d: ImportDraft, nav: PageNav, pick: () -> Unit, discard: () -> Unit) {
    PeekArea {
        Header(if (d.files.size > 1) "Couldn't read these files" else "Couldn't read this file",
            d.files.mapNotNull { it.name }.joinToString(", ").ifEmpty { null }, nav, kicker = "GPX file")
        ActionRow {
            ActionButton("Choose another file", ImportIcon, primary = true, onClick = pick)
            ActionButton("Close", null, onClick = discard)
        }
    }
    d.failed.forEach { (f, p) ->
        if (d.failed.size > 1) Section(f.name ?: "File")
        Text(p.message, style = Type.body, modifier = Modifier.padding(top = 12.dp))
    }
}

private fun Set<Int>.toggle(i: Int) = if (i in this) this - i else this + i

/** Frames everything in the file; a single point is centred instead of zoomed into. */
private fun show(d: ImportDraft, actions: ShellActions) {
    val b = d.bounds() ?: return
    if (b.east - b.west < 0.002 && b.north - b.south < 0.002) actions.command(MapCommand.CenterOn(b.center.lat, b.center.lon))
    else actions.frame(b)
}

/**
 * After saving import [id]: one route or one place opens its own page; several things open their
 * Library list, newest first, where they now sit at the top. A plan in progress underneath is left alone, and if another
 * page (such as a newer import) is on top, only this import's page is removed.
 */
fun ShellState.afterImport(id: String, saved: ImportDraft.Saved): ShellState {
    val page = Route.ImportGpx(id)
    if (route != page) return copy(stack = stack.filterNot { it == page })
    val base = back()
    return when {
        saved.routes.size == 1 && saved.places.isEmpty() -> base.open(Route.SavedRoute(saved.routes[0].id))
        saved.routes.isEmpty() && saved.places.size == 1 -> base.open(Route.Place(saved.places[0].id))
        base.plan != null -> base
        else -> (if (Route.Library in base.stack) base.open(Route.Library) else base.home().open(Route.Library))
            .copy(list = ListView()).showYours(if (saved.routes.isEmpty()) YourKind.Places else YourKind.Routes)
    }
}
