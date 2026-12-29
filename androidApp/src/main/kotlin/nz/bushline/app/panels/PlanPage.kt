package nz.bushline.app.panels

import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.lazy.itemsIndexed
import nz.bushline.app.shell.SheetList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.library.RouteSave
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.OriginalLegs
import nz.bushline.app.shell.sameDraft
import nz.bushline.app.shell.PointEdit
import nz.bushline.app.shell.canInsertAfter
import nz.bushline.app.shell.closeLoop
import nz.bushline.app.shell.straightMeasure
import nz.bushline.shared.offline.DrawnBoundary
import nz.bushline.app.shell.named
import nz.bushline.app.shell.redoEdit
import nz.bushline.app.shell.rememberPreview
import nz.bushline.app.shell.removePoint
import nz.bushline.app.shell.renamePoint
import nz.bushline.app.shell.setArriving
import nz.bushline.app.shell.setFollow
import nz.bushline.app.shell.setLegMode
import nz.bushline.app.shell.follows
import nz.bushline.app.shell.reverseRoute
import nz.bushline.app.shell.undoEdit
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YOUR_POSITION
import nz.bushline.app.shell.hasOneEnd
import nz.bushline.app.shell.isAt
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner

/**
 * Drawing a route, or measuring one. Taps on the map add points; a leg follows the lines between its
 * ends when there are any, otherwise it is straight and dashed. Measuring is the same, unsaved.
 */
@Composable
fun ColumnScope.PlanPage(state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi) {
    val plan = state.plan ?: return PageHeader("Nothing to plan", onClose = { actions.update { it.back() } })
    val preview = actions.preview ?: rememberPreview(plan, remember(doc) { PlanLegs(doc) })
    val legs = preview.legs
    val pinned = remember(plan.points, plan.kept) { PlanMath.pinned(plan) }
    val existing = plan.routeId?.let { id -> live.yours.routes.firstOrNull { it.id == id } }
    val scope = rememberCoroutineScope()
    var saveFailed by remember(plan.session) { mutableStateOf(false) }
    var saveCopy by remember(plan.session, plan.routeId) { mutableStateOf(false) }
    var writing by remember(plan.session) { mutableStateOf(false) }
    val busy = actions.placing || !preview.ready || writing

    fun set(f: (PlanDraft) -> PlanDraft) = actions.update { s ->
        if (s.plan?.session != plan.session || actions.placing) s else s.copy(plan = f(s.plan), confirm = null)
    }
    fun selectPoint(i: Int, kind: PointEdit.Action) {
        actions.update { s ->
            if (s.plan?.session != plan.session || actions.placing) s
            else s.copy(plan = s.plan.copy(editing = PointEdit(i, kind)), detent = Detent.Peek, confirm = null)
        }
    }
    fun show(i: Int) {
        val p = plan.points[i]
        actions.update { it.copy(detent = Detent.Peek) }
        actions.command(MapCommand.CenterOn(p.lat, p.lon))
    }
    fun save() {
        if (busy || !actions.placementIdle()) return
        writing = true
        saveFailed = false
        scope.launch {
            val copy = saveCopy
            val saved = withContext(Dispatchers.Default) {
                val result = PlanMath.save(plan, legs, doc, existing = existing, places = live.places?.index)
                if (copy) result.copy(id = java.util.UUID.randomUUID().toString(), createdMillis = result.updatedMillis,
                    name = "${result.name} (copy)") else result
            }
            actions.live.yours.saveRoute(saved, if (copy) null else plan.baseUpdated) { result ->
                writing = false
                if (result == RouteSave.SAVED) actions.update { s ->
                    when {
                        s.plan?.session != plan.session -> s
                        // If drawing continued during the disk write, keep those edits in this draft.
                        !sameDraft(s.plan, plan) || !actions.placementIdle() || s.route != Route.Plan ->
                            s.copy(plan = s.plan.copy(routeId = saved.id, name = saved.name, baseUpdated = saved.updatedMillis,
                                opened = PlanMath.editDraft(saved),
                                kept = OriginalLegs(plan.points, legs, plan.legModes), keptFollow = plan.follow, sourceTrack = null,
                                reversed = s.plan.reversed != plan.reversed))
                        else -> s.copy(plan = null, stack = s.stack.filterNot { it == Route.Plan }).open(Route.SavedRoute(saved.id))
                    }
                } else if (result == RouteSave.CHANGED) saveCopy = true else saveFailed = true
            }
        }
    }

    fun name(index: Int) {
        actions.update { it.copy(plan = it.plan?.copy(naming = index), detent = Detent.Peek, confirm = null) }
    }
    fun pointChoices(i: Int) = buildList {
        add(MenuChoice(if (plan.pointNames.containsKey(i)) "Rename point" else "Name point", Icons.Edit) { name(i) })
        if (plan.pointNames.containsKey(i)) add(MenuChoice("Clear point name", Icons.Close) { set { it.renamePoint(i, null) } })
        if (i > 0 && plan.canInsertAfter(i - 1, pinned)) {
            val leg = i - 1
            val direct = plan.follows(leg)
            val label = if (direct) "Straight from point $i" else "Follow paths from point $i"
            add(MenuChoice(label, Icons.Route) { set { it.setLegMode(leg, !direct) } })
            if (leg in plan.legModes) add(MenuChoice("Use route setting from $i", Icons.Undo) { set { it.setLegMode(leg, null) } })
        }
    }

    val edit = plan.editing
    val choices = buildList {
        if (plan.redo.isNotEmpty()) add(MenuChoice("Redo", Icons.Redo) { set { it.redoEdit() } })
        if (!plan.measuring && plan.points.isNotEmpty()) add(MenuChoice(
            if (plan.name.isBlank()) "Name route" else "Rename route", Icons.Edit,
        ) { name(-1) })
        if (plan.points.isNotEmpty()) add(MenuChoice("Fit on map", Icons.Frame) {
            if (plan.points.size == 1) show(0) else {
                actions.update { it.copy(detent = Detent.Peek) }
                scope.launch {
                    val bounds = withContext(Dispatchers.Default) {
                        BoundingBox.around(legs.asSequence().flatMap { it.points }.map { it.latLon }.asIterable())
                    }
                    bounds?.let(actions.frame)
                }
            }
        })
        if (plan.points.size >= 2) {
            if (plan.points.first() != plan.points.last()) add(MenuChoice("Close loop", Icons.Route) { set { it.closeLoop() } })
            if (pinned.isEmpty()) add(MenuChoice("Reverse direction", Icons.Swap) { set { it.reverseRoute() } })
        }
    }
    val notes = remember(legs) { LegText.notes(legs, straightLegs = legs.any { it.mode == LegMode.STRAIGHT }) }
    SheetList(state.detent, heading = {
        PeekArea {
            PlanHeading(stacked = plan.hasOneEnd && largeText(), summary = { PlanSummary(plan, preview, existing, actions.placing, it) }) {
                if (edit == null && plan.undo.isNotEmpty() && !actions.placing)
                    RoundIcon(Icons.Undo, "Undo", { set { it.undoEdit() } }, plain = true)
                if (edit?.action != PointEdit.Action.Select)
                    RoundIcon(Icons.Search, "Find a point", { actions.update { it.open(Route.FindPoint) } })
                RoundIcon(Icons.Close, when { edit != null -> "Cancel point edit"; plan.measuring -> "Stop measuring"; else -> "Close plan" },
                    { actions.update { it.backOrConfirm() } })
            }
            // Above the switch, so what the next press is meant for stays put when a position arrives.
            val here = live.location.fix?.takeIf(live::isFresh)?.point
            if (here != null && plan.hasOneEnd && !actions.placing && plan.naming == null && state.interrupted == null && !plan.isAt(here))
                ListRow(YOUR_POSITION, null, null, { actions.addPoint(here, YOUR_POSITION, false) },
                    leading = { Mark(Icons.Locate, Alidade.Fix) }, divider = false)
            when {
                state.confirm == Confirm.DiscardPlan -> {
                    Text("Discard this plan?", style = Type.label, modifier = Modifier.padding(top = 6.dp))
                    ActionRow {
                        ActionButton("Keep drawing", null, onClick = { actions.update { it.copy(confirm = null) } })
                        ActionButton("Discard", Icons.Trash, primary = true, onClick = { actions.update { it.copy(confirm = null).back() } })
                    }
                }
                state.interrupted != null && !plan.measuring -> {
                    Text("An earlier draft is still saved. Which plan do you want to keep?", style = Type.label)
                    ActionRow {
                        ActionButton("Earlier draft", Icons.Undo, onClick = { actions.update { it.resumeInterrupted() } })
                        ActionButton("This one", Icons.Check, primary = true, onClick = {
                            actions.update { it.copy(interrupted = null) }
                        })
                    }
                }
                plan.naming != null -> {
                    val i = plan.naming
                    val label = if (i < 0) "route" else "point ${i + 1}"
                    val suggested = if (i < 0) plan.name else plan.pointNames[i].orEmpty()
                    Eyebrow(if (i < 0) "Route name" else "Name for $label")
                    RenameField(suggested, subject = label) { title ->
                        actions.update { s -> if (s.plan?.session != plan.session) s else s.copy(plan = s.plan.named(title)) }
                    }
                }
                edit?.action == PointEdit.Action.Select -> ActionRow {
                    val i = edit.index
                    if (i !in pinned) ActionButton("Move", Icons.Pin, onClick = { selectPoint(i, PointEdit.Action.Move) })
                    if (plan.canInsertAfter(i, pinned)) ActionButton("Add after", Icons.Plus, onClick = { selectPoint(i, PointEdit.Action.InsertAfter) })
                    if (i !in pinned) ActionButton("Remove", null, onClick = { set { it.removePoint(i) } })
                    else ActionButton("Show on map", Icons.Frame, onClick = { show(i) })
                    MoreMenu("selected point", pointChoices(i))
                }
                edit != null -> Unit
                else -> ActionRow {
                    FollowSwitch(plan.follow, roads = preview.roads) { v -> set { it.setFollow(v) } }
                    Box(Modifier.weight(1f))
                    // On a narrow phone these go to the next line together.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (plan.points.size >= 2 && !busy)
                            ActionButton(when { saveCopy -> "Save a copy"; plan.measuring -> "Keep as route"; else -> "Save route" }, null,
                                primary = true, onClick = ::save, modifier = Modifier.weight(1f, fill = false).padding(end = 4.dp))
                        else if (writing) Text("Saving…", style = Type.meta)
                        if (plan.hasOneEnd && !actions.placing) InlineChoices(listOf(false, true), plan.arriving, { if (it) "To" else "From" }, Modifier.testTag("plan-end")) { to ->
                            set { it.setArriving(to) }
                        }
                        if (choices.isNotEmpty() && !actions.placing) MoreMenu("route", choices)
                    }
                }
            }
            if (edit == null && state.confirm == null && !busy && plan.straightMeasure && plan.points.size >= 3) {
                val loop = preview.loop
                if (loop == null && plan.points.first() != plan.points.last()) {
                    ActionButton("Close to measure area", Icons.Frame, { set { it.closeLoop() } },
                        Modifier.testTag("measure-area"))
                } else if (loop != null) {
                    if (loop.km2 == null) Note(when (loop.problem) {
                        DrawnBoundary.Problem.CROSSED -> "The outline crosses itself. Move a point or undo."
                        DrawnBoundary.Problem.DATELINE -> "Keep the loop on one side of the date line."
                        else -> "Spread the points further apart to measure an area."
                    }) else ActionRow(Modifier.testTag("measured-area")) {
                        Text("Area ≈ ${Units.area(loop.km2)}", style = Type.label)
                        val offline = offlineAreas()
                        if (loop.canDownload && offline.configured) {
                            Box(Modifier.weight(1f))
                            ActionButton("Offline map", Icons.Download, {
                                val drawing = DrawnBoundary.from(loop.ring)
                                offline.draft.value = downloadDraft(state.basemap).copy(drawing = drawing).finish()
                                actions.update { it.open(Route.NewArea) }
                                actions.frame(checkNotNull(BoundingBox.around(plan.points)))
                            })
                        }
                    }
                }
            }
            if (saveCopy) Note("The original route changed or was deleted. Save a copy to keep these edits.")
            if (saveFailed) Note("Couldn't save this route. Check the phone’s storage. Your plan is still here.")
        }
        if (!plan.measuring && plan.points.size > 1) {
            HorizontalDivider(Modifier.padding(top = 6.dp), color = Alidade.Line2)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("plan-elevation")
                    .clickable(enabled = !busy, role = Role.Button) { actions.update { it.open(Route.PlanProfile) } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Profile, null, tint = Alidade.Ink2, modifier = Modifier.size(20.dp))
                Text(if (busy) "Waiting for the route…" else "Elevation & walking time",
                    style = Type.label, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
            }
        }
        if (plan.points.isNotEmpty()) Section("Points")
        if (plan.legModes.isNotEmpty()) Note("Legs marked below keep their own setting when you change the route switch.")
    }) {
        itemsIndexed(plan.points) { i, p ->
            val leg = legs.getOrNull(i - 1)
            val detail = leg?.let {
                LegText.leg(it) ?: (Units.distance(it.length) + " " + if (it.mode == LegMode.FOLLOWS_LINE) "along ${PlanMath.along(it.lineIds, doc)}"
                else if (it.mode == LegMode.IMPORTED) "on the original line"
                else if (RoutePlanner.isGap(legs, i - 1)) "gap, not counted"
                else "straight, heading ${Units.degrees(Geodesy.bearing(plan.points[i - 1], p))}")
            } ?: if (plan.arriving) "Finish" else "Start"
            val start = i == 0 && !plan.arriving
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).background(if (start) Alidade.Ink else Alidade.Tint, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = Type.number.copy(fontSize = 13.sp, color = if (start) Alidade.Paper else Alidade.Ink))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    plan.pointNames[i]?.let { Text(it, style = Type.label) }
                    plan.legModes[i - 1]?.let { enabled ->
                        Text(if (enabled) "Follow paths from $i" else "Straight from $i",
                            style = Type.label.copy(color = Alidade.RouteInk))
                    }
                    Text(detail, style = if (plan.pointNames[i] == null) Type.body else Type.meta,
                        maxLines = if (largeText()) 8 else 4, overflow = TextOverflow.Ellipsis)
                }
                MoreMenu("point ${i + 1}", buildList {
                    add(MenuChoice("Show on map", Icons.Frame) { show(i) })
                    addAll(pointChoices(i))
                    if (i !in pinned) add(MenuChoice("Move point", Icons.Pin) { show(i); selectPoint(i, PointEdit.Action.Move) })
                    if (plan.canInsertAfter(i, pinned)) add(MenuChoice("Add after", Icons.Plus) { show(i); selectPoint(i, PointEdit.Action.InsertAfter) })
                    if (i !in pinned) add(MenuChoice("Remove point", Icons.Trash) { set { it.removePoint(i) } })
                })
            }
        }
        if (plan.points.isNotEmpty()) item {
            Column {
                notes.forEach { Note(it) }
                if (pinned.isNotEmpty()) Note("Points at the ends of a line from a file can't be removed, so the line is never lost.")
            }
        }
    }
}
