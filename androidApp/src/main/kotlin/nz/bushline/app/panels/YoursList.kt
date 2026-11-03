package nz.bushline.app.panels

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.share.Sharing
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.ListSort
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YourKind
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.plan.Exchange

/**
 * One kind of your things, to find and look after: search by name, newest or nearest first, open one
 * on the map, or rename, share or delete it from its row. Deleting can be undone for a few seconds.
 */
@Composable
fun ColumnScope.YoursListPage(kind: YourKind, state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val centre = state.camera?.target
    val focus = LocalFocusManager.current
    val undo = rememberUndo()
    var renaming by remember { mutableStateOf<String?>(null) }
    // A walk is only removed from disk once its undo has passed, so until then it is just hidden here.
    var hidden by remember { mutableStateOf(setOf<String>()) }
    val all = yourItems(live, centre, listOf(kind)).filterNot { it.id in hidden }
    val shown = arrange(all, state.list.query, state.list.sort, centre)
    val import = importGpx()
    PeekArea {
        Header(kind.label, listMeta(kind, all, live), nav)
        if (all.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(state.list.query,
                onQuery = { q -> actions.update { it.copy(list = it.list.copy(query = q)) } },
                onFocus = { actions.update { s -> if (s.detent == Detent.Full) s else s.copy(detent = Detent.Full) } },
                onDone = { focus.clearFocus() },
                modifier = Modifier.weight(1f), hint = "Search ${kind.label.lowercase()}", tag = "list-search")
            Spacer(Modifier.width(6.dp))
            SortSwitch(state.list.sort, { s -> actions.update { it.copy(list = it.list.copy(sort = s)) } })
        }
        if (kind == YourKind.Routes) ActionRow {
            ActionButton("Plan a route", Icons.Route, primary = true, onClick = { actions.update { it.startPlan(PlanDraft()) } })
            import?.let { ActionButton("Import GPX", Icons.Download, onClick = it) }
        }
        UndoBar(undo)
    }
    if (all.isEmpty()) return Teach(kind, import != null)
    if (shown.isEmpty()) return Text("No ${kind.label.lowercase()} called “${state.list.query.trim()}”.", style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
    val context = LocalContext.current
    shown.forEachIndexed { i, item ->
        if (item.id == renaming) RenameField(item.title) { name -> name?.let { rename(item, it, live, actions) }; renaming = null }
        else ManagedRow(item, nearby = state.list.sort == ListSort.Nearby && centre != null, centre, divider = i != shown.lastIndex,
            open = { actions.update { s -> s.open(item.route) }; item.frame(actions) },
            choices = listOf(
                MenuChoice("Rename", Icons.Edit) { renaming = item.id },
                MenuChoice(if (kind == YourKind.Places) "Share" else "Share as GPX", Icons.Share) { share(context, item, live) },
                MenuChoice("Delete", Icons.Trash) {
                    val p = remove(item, live, actions) { hidden = hidden + item.id }
                    p?.let { undo.offer(Pending(it.label, { it.restore(); hidden = hidden - item.id }, it.commit)) }
                },
            ))
    }
}

@Composable
private fun ManagedRow(item: YourItem, nearby: Boolean, centre: nz.bushline.shared.geo.LatLon?, divider: Boolean, open: () -> Unit, choices: List<MenuChoice>) {
    // Sorted by distance, every row says how far it is; otherwise only places do, as their figure.
    val away = if (nearby && item.kind != YourKind.Places) centre?.let { c -> item.distanceFrom(c) }?.let { if (it < 50) "here" else "${Units.distance(it)} away" } else null
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Open and show on the map", onClick = open)
            .padding(vertical = 8.dp).testTag("item-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
            Mark(item.icon, item.tint, item.ink)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(item.title, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(item.detail, away).joinToString(" · "), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            item.figure?.let { Text(it, style = Type.number.copy(fontSize = 15.sp, color = Alidade.Ink2), modifier = Modifier.padding(start = 8.dp)) }
        }
        MoreMenu(item.title, choices)
    }
    if (divider) HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
}

private fun listMeta(kind: YourKind, items: List<YourItem>, live: LiveUi): String {
    val n = items.size
    if (n == 0) return "None yet"
    val ids = items.map { it.id }.toSet()
    val count = "$n ${if (n == 1) kind.one else kind.label.lowercase()}"
    return when (kind) {
        YourKind.Routes -> "$count · ${Units.distance(live.yours.routes.filter { it.id in ids }.sumOf { it.length })} planned"
        YourKind.Walks -> "$count · ${Units.distance(live.walks.filter { it.id in ids }.sumOf { it.distance })} walked"
        YourKind.Places -> count
    }
}

/** What to do to make the first one, since an empty list is where people look for it. */
@Composable
private fun ColumnScope.Teach(kind: YourKind, canImport: Boolean) {
    val (title, how) = when (kind) {
        YourKind.Routes -> "Plan your first route" to
            "Tap Plan a route, then tap the map to add points. Legs follow DOC tracks where both ends are on one, and are drawn dashed where they go cross-country." +
            if (canImport) " Routes from other apps come in with Import GPX." else ""
        YourKind.Places -> "Keep a place" to
            "Long-press anywhere on the map to drop a pin, then tap Save. To keep where you are, tap your blue dot and Save. Huts and campsites have Save too."
        YourKind.Walks -> "Record a walk" to
            "Open one of your routes or a DOC track and tap Follow. Bushline records the walk, with the screen off too, and it appears here when you end it."
    }
    Text(title, style = Type.label, modifier = Modifier.padding(top = 16.dp))
    Text(how, style = Type.meta, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
}

private fun rename(item: YourItem, name: String, live: LiveUi, actions: ShellActions) {
    val y = actions.live.yours
    when (item.kind) {
        YourKind.Routes -> live.yours.routes.firstOrNull { it.id == item.id }?.let { y.saveRoute(it.copy(name = name, updatedMillis = System.currentTimeMillis())) {} }
        YourKind.Places -> live.yours.places.firstOrNull { it.id == item.id }?.let { y.savePlace(it.copy(name = name)) {} }
        YourKind.Walks -> y.renameWalk(item.id, name)
    }
}

private fun share(context: Context, item: YourItem, live: LiveUi) {
    when (item.kind) {
        YourKind.Routes -> live.yours.routes.firstOrNull { it.id == item.id }?.let { Sharing.gpx(context, it.name, Exchange.routeGpx(it)) }
        YourKind.Places -> live.yours.places.firstOrNull { it.id == item.id }?.let { Sharing.text(context, it.name, Exchange.placeText(it.name, it.at.latLon)) }
        YourKind.Walks -> live.walks.firstOrNull { it.id == item.id }?.let { Sharing.gpx(context, it.title, Exchange.recordingGpx(it)) }
    }
}

/**
 * Routes and places are deleted at once and put back on undo, so the map updates straight away. A
 * walk's journal can't be put back, so it is only [hide]n until the undo has passed.
 */
private fun remove(item: YourItem, live: LiveUi, actions: ShellActions, hide: () -> Unit): Pending? {
    val y = actions.live.yours
    val label = "Deleted “${item.title}”"
    return when (item.kind) {
        YourKind.Routes -> live.yours.routes.firstOrNull { it.id == item.id }?.let { r -> y.deleteRoute(r.id); Pending(label, { y.saveRoute(r) {} }) }
        YourKind.Places -> live.yours.places.firstOrNull { it.id == item.id }?.let { p -> y.deletePlace(p.id); Pending(label, { y.savePlace(p) {} }) }
        YourKind.Walks -> { hide(); Pending(label, {}, { y.deleteWalk(item.id) }) }
    }
}
