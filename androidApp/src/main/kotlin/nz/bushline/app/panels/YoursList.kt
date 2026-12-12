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
import androidx.compose.foundation.lazy.itemsIndexed
import nz.bushline.app.shell.SheetList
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
import nz.bushline.app.share.rememberGpxShare
import nz.bushline.app.share.GpxShare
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
    val mine = rememberYourItems(live, kind)
    val nearby = state.list.sort == ListSort.Nearby
    val all = remember(mine, undo.gone) { if (undo.gone.isEmpty()) mine else mine?.filterNot { it.id in undo.gone } }
    val large = (all?.size ?: 0) > LARGE_LIBRARY
    val near = if (nearby && all != null) libraryResult(large, all, centre) { distances(all, centre) } else emptyMap()
    val shown = if (all == null || near == null) null else libraryResult(large, all, state.list, near) {
        arrange(all, state.list.query, state.list.sort, near)
    }
    val import = gpxPicker()
    val context = LocalContext.current
    val export = rememberGpxShare()
    SheetList(state.detent.takeIf { state.route == nz.bushline.app.shell.Route.Yours(kind) }, loading = shown == null, heading = {
        PeekArea {
            Header(kind.label, null, nav)
            // Large text gives the search field its own line rather than squeezing it beside the sort switch.
            if (live.itemCount(kind) > 0) FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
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
        when {
            shown == null -> Text("Loading…", style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
            all.isNullOrEmpty() -> Teach(kind)
            shown.isEmpty() -> Text("No ${kind.label.lowercase()} match “${state.list.query.trim()}”.", style = Type.meta,
                modifier = Modifier.padding(vertical = 14.dp))
        }
    }) {
        // The menu and rename state stay attached to their row as the order changes.
        if (shown != null) itemsIndexed(shown, key = { _, row -> row.id }) { i, row ->
            val item = remember(row, centre) {
                if (centre != null && row.point != null) row.copy(figure = Geo.away(centre, row.point)) else row
            }
            when (item.id) {
                undo.pending?.id -> UndoBar(undo)
                renaming -> RenameField(item.title) { name -> name?.let { rename(item, it, live, actions) }; renaming = null }
                else -> ManagedRow(item, near?.get(item.id)?.takeIf { nearby && item.point == null }?.let { if (it < 50) "here" else "${Units.distance(it)} away" },
                    divider = i != shown.lastIndex,
                    open = { actions.update { s -> s.open(item.route) }; item.frame(actions) },
                    choices = listOfNotNull(
                        MenuChoice("Rename", Icons.Edit) { renaming = item.id },
                        if (kind == YourKind.Walks && item.bounds == null) null else
                            MenuChoice(if (kind == YourKind.Places) "Share" else "Share as GPX", Icons.Share) { share(context, item, live, export) },
                        if (kind == YourKind.Places) MenuChoice(if (item.note.isBlank()) "Share as GPX" else "Share GPX with notes", Icons.Pin) {
                            live.yours.places.firstOrNull { it.id == item.id }?.let(export::place)
                        } else null,
                        MenuChoice("Delete", Icons.Trash) { undo.offer(Pending(item.id, "Deleted “${item.title}”", { remove(item, actions) })) },
                    ))
            }
        }
    }
}

@Composable
private fun ManagedRow(item: YourItem, away: String?, divider: Boolean, open: () -> Unit, choices: List<MenuChoice>) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Open and show on the map", onClick = open)
            .padding(vertical = 8.dp).testTag("item-${item.id}"), verticalAlignment = Alignment.CenterVertically) {
            RowText(item.title, listOfNotNull(item.detail.ifBlank { null }, away).joinToString(" · "), item.figure, Modifier.weight(1f))
        }
        MoreMenu(item.title, choices)
    }
    if (divider) HorizontalDivider(color = Alidade.Line2)
}

/** What to do to make the first one, since an empty list is where people look for it. */
@Composable
private fun ColumnScope.Teach(kind: YourKind) {
    val (title, how) = when (kind) {
        YourKind.Routes -> "Plan your first route" to
            "Tap Plan a route, then tap the map to add points. Routes from other apps come in with Import GPX."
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
        YourKind.Routes -> live.yours.routes.firstOrNull { it.id == item.id }?.let { y.saveRoute(it.copy(name = name, updatedMillis = maxOf(it.updatedMillis + 1, System.currentTimeMillis())), it.updatedMillis) {} }
        YourKind.Places -> live.yours.places.firstOrNull { it.id == item.id }?.let { y.savePlace(it.copy(name = name)) {} }
        YourKind.Walks -> y.renameWalk(item.id, name)
    }
}

private fun share(context: Context, item: YourItem, live: LiveUi, export: GpxShare) {
    when (item.kind) {
        YourKind.Routes -> live.yours.routes.firstOrNull { it.id == item.id }?.let { export.route(it) }
        YourKind.Places -> live.yours.places.firstOrNull { it.id == item.id }?.let { Sharing.text(context, it.name, Exchange.placeText(it.name, it.at.latLon)) }
        YourKind.Walks -> live.walks.firstOrNull { it.id == item.id }?.let { export.walk(it) }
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
