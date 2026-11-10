package nz.bushline.app.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow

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
import androidx.compose.runtime.key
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
import nz.bushline.shared.tracking.SessionState

/**
 * One kind of your things, to find and look after: search by name, newest or nearest first, open one
 * on the map, or rename, share or delete it from its row. A deleted row turns into its own undo for a
 * few seconds; only then is anything removed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.YoursListPage(kind: YourKind, state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val centre = state.camera?.target
    val focus = LocalFocusManager.current
    val undo = rememberUndo()
    var renaming by remember { mutableStateOf<String?>(null) }
    // Items are built once per library change and measured once per map position, never per keystroke or frame.
    val mine = remember(live.yours, live.walks, kind) { yourItems(live, listOf(kind)) }
    val near = remember(mine, centre) { distances(mine, centre) }
    val all = remember(mine, centre) { withBearings(mine, centre) }.filterNot { it.id in undo.gone }
    val kept = all.filterNot { it.id == undo.pending?.id }
    val shown = remember(all, state.list.query, state.list.sort, near) { arrange(all, state.list.query, state.list.sort, near) }
    // Sorted by distance, every row says how far it is; otherwise only places do, as their figure.
    val nearby = state.list.sort == ListSort.Nearby
    val import = gpxPicker()
    PeekArea {
        Header(kind.label, listMeta(kind, kept), nav)
        // Large text gives the search field its own line rather than squeezing it beside the sort switch.
        if (all.isNotEmpty()) FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically, maxItemsInEachRow = if (largeText()) 1 else 2) {
            SearchField(state.list.query,
                onQuery = { q -> actions.update { it.copy(list = it.list.copy(query = q)) } },
                onFocus = { actions.update { s -> if (s.detent == Detent.Full) s else s.copy(detent = Detent.Full) } },
                onDone = { focus.clearFocus() },
                modifier = Modifier.weight(1f), hint = "Search ${kind.label.lowercase()}", tag = "list-search")
            SortSwitch(state.list.sort, { s -> actions.update { it.copy(list = it.list.copy(sort = s)) } })
        }
        if (kind == YourKind.Routes) ActionRow {
            ActionButton("Plan a route", Icons.Route, primary = true, onClick = { actions.update { it.startPlan(PlanDraft()) } })
            ActionButton("Import GPX", ImportIcon, onClick = import)
        }
        if (kind == YourKind.Walks && live.recording.let { it == null || it.state == SessionState.STOPPED }) ActionRow {
            ActionButton("Record a walk", Icons.Walk, primary = true, onClick = actions.live.recordWalk)
        }
    }
    if (all.isEmpty()) return Teach(kind)
    if (shown.isEmpty()) return Text("No ${kind.label.lowercase()} called “${state.list.query.trim()}”.", style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
    val context = LocalContext.current
    // Keyed by id, so an open menu or a rename stays with its item when the order changes under it.
    shown.forEachIndexed { i, item -> key(item.id) {
        when (item.id) {
            undo.pending?.id -> UndoBar(undo)
            renaming -> RenameField(item.title) { name -> name?.let { rename(item, it, live, actions) }; renaming = null }
            else -> ManagedRow(item, near[item.id]?.takeIf { nearby && item.point == null }?.let { if (it < 50) "here" else "${Units.distance(it)} away" },
                divider = i != shown.lastIndex,
                open = { actions.update { s -> s.open(item.route) }; item.frame(actions) },
                choices = listOf(
                    MenuChoice("Rename", Icons.Edit) { renaming = item.id },
                    MenuChoice(if (kind == YourKind.Places) "Share" else "Share as GPX", Icons.Share) { share(context, item, live) },
                    MenuChoice("Delete", Icons.Trash) { undo.offer(Pending(item.id, "Deleted “${item.title}”", { remove(item, actions) })) },
                ))
        }
    } }
}

@Composable
private fun ManagedRow(item: YourItem, away: String?, divider: Boolean, open: () -> Unit, choices: List<MenuChoice>) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Open and show on the map", onClick = open)
            .padding(vertical = 8.dp).testTag("item-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
            Mark(item.icon, item.tint, item.ink)
            RowText(item.title, listOfNotNull(item.detail, away).joinToString(" · "), item.figure, Modifier.weight(1f).padding(start = 12.dp))
        }
        MoreMenu(item.title, choices)
    }
    if (divider) HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
}

private fun listMeta(kind: YourKind, items: List<YourItem>): String {
    val n = items.size
    if (n == 0) return "None yet"
    val count = "$n ${if (n == 1) kind.one else kind.label.lowercase()}"
    return when (kind) {
        YourKind.Routes -> "$count · ${Units.distance(items.sumOf { it.metres })} planned"
        YourKind.Walks -> "$count · ${Units.distance(items.sumOf { it.metres })} walked"
        YourKind.Places -> count
    }
}

/** What to do to make the first one, since an empty list is where people look for it. */
@Composable
private fun ColumnScope.Teach(kind: YourKind) {
    val (title, how) = when (kind) {
        YourKind.Routes -> "Plan your first route" to
            "Tap Plan a route, then tap the map to add points. Legs follow DOC tracks where both ends are on one, and are drawn dashed where they go cross-country. " +
            "Routes from other apps come in with Import GPX."
        YourKind.Places -> "Keep a place" to
            "Long-press anywhere on the map to drop a pin, then tap Save. To keep where you are, tap your blue dot and Save. Huts and campsites have Save too."
        YourKind.Walks -> "Record your first walk" to
            "Tap Record a walk, or Follow on one of your routes or a DOC track. Bushline records where you go, with the screen off too, and the walk appears here when you end it."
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

private fun remove(item: YourItem, actions: ShellActions) {
    val y = actions.live.yours
    when (item.kind) {
        YourKind.Routes -> y.deleteRoute(item.id)
        YourKind.Places -> y.deletePlace(item.id)
        YourKind.Walks -> y.deleteWalk(item.id)
    }
}
