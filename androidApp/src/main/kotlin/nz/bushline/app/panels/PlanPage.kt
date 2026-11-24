package nz.bushline.app.panels

import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.style.TextOverflow
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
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
    val graph by PlanMath.rememberGraph(doc)
    val legs by PlanLegs.remember(plan, graph)
    val length = RoutePlanner.length(legs)
    // Read from the plan itself, not the legs worked out in the background, so a quick second tap can't slip past.
    val pinned = remember(plan.points, plan.kept) { PlanMath.pinned(plan) }
    val followed = legs.filter { it.mode == LegMode.FOLLOWS_LINE }.sumOf { it.length }
    val existing = plan.routeId?.let { id -> live.yours.routes.firstOrNull { it.id == id } }
    val set = { f: (nz.bushline.app.shell.PlanDraft) -> nz.bushline.app.shell.PlanDraft -> actions.update { s -> s.copy(plan = s.plan?.let(f)) } }
    var saveFailed by remember { mutableStateOf(false) }
    val close = {
        actions.update { s -> if (plan.points.size >= 2 && !plan.measuring && s.confirm == null) s.copy(confirm = Confirm.DiscardPlan) else s.back() }
    }
    PeekArea {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).testTag("plan-summary")) {
                Eyebrow(when { plan.measuring -> "Measuring"; existing != null -> "Editing ${existing.name}"; else -> "Plan a route" })
                if (plan.points.size < 2) Text(if (plan.points.isEmpty()) "Tap the map to start" else "Tap the next point",
                    style = Type.title.copy(color = Alidade.Ink2))
                // The facts sit beside the distance while they fit and drop whole to their own line when they don't,
                // so a long ground share never wraps underneath the number.
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.Bottom) {
                    Text(Units.distance(length), style = Type.big)
                    val share = LegText.share(legs) ?: if (length > 0 && followed > 0) "${(followed / length * 100).toInt()}% on DOC tracks" else null
                    Text(listOfNotNull("${plan.points.size} points", share).joinToString(" · "),
                        style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
            if (plan.points.isNotEmpty() && plan.points.lastIndex !in pinned) RoundIcon(Icons.Undo, "Undo last point", { set { d -> if (d.points.lastIndex in PlanMath.pinned(d)) d else d.copy(points = d.points.dropLast(1)) } })
            RoundIcon(Icons.Close, if (plan.measuring) "Stop measuring" else "Close plan", close)
        }
        if (state.confirm == Confirm.DiscardPlan) {
            Text("Discard this plan?", style = Type.label, modifier = Modifier.padding(top = 6.dp))
            ActionRow {
                ActionButton("Keep drawing", null, onClick = { actions.update { it.copy(confirm = null) } })
                ActionButton("Discard", Icons.Trash, primary = true, onClick = { actions.update { it.copy(confirm = null).back() } })
            }
        } else ActionRow {
            FollowSwitch(plan.follow, roads = PlanLegs.network?.name?.collectAsState()?.value != null) { v -> set { it.copy(follow = v) } }
            Box(Modifier.weight(1f))
            if (plan.points.size >= 2) ActionButton(if (plan.measuring) "Keep as a route" else "Save route", Icons.Check, primary = true, onClick = {
                val saved = PlanMath.save(plan, PlanMath.legs(plan, graph), doc, existing = existing)
                saveFailed = false
                actions.live.yours.saveRoute(saved) { ok ->
                    // Points added while the write ran are not lost: keep drawing, now as edits to the saved route.
                    if (ok) actions.update { s ->
                        when {
                            s.plan?.session != plan.session -> s
                            s.plan.points != plan.points || s.plan.follow != plan.follow -> s.copy(plan = s.plan.copy(routeId = saved.id, name = saved.name))
                            else -> s.copy(plan = null, stack = s.stack.filterNot { it == Route.Plan }).open(Route.SavedRoute(saved.id))
                        }
                    }
                    else saveFailed = true
                }
            })
        }
    }
    if (saveFailed) Text("Couldn't save: the phone's storage refused it. Your plan is still here.",
        style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 8.dp))
    if (plan.points.isEmpty()) return
    Section("Points")
    plan.points.forEachIndexed { i, p ->
        val leg = legs.getOrNull(i - 1)
        val detail = leg?.let {
            LegText.leg(it) ?: (Units.distance(it.length) + " " + if (it.mode == LegMode.FOLLOWS_LINE) "along ${PlanMath.along(it.lineIds, doc)}"
            else if (it.mode == LegMode.IMPORTED) "as in the file"
            else if (RoutePlanner.isGap(legs, i - 1)) "gap, not counted"
            else "straight, heading ${Units.degrees(Geodesy.bearing(plan.points[i - 1], p))}")
        } ?: "Start"
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).background(if (i == 0) Alidade.Ink else Alidade.Tint, CircleShape), contentAlignment = Alignment.Center) {
                Text("${i + 1}", style = Type.number.copy(fontSize = 13.sp, color = if (i == 0) Alidade.Paper else Alidade.Ink))
            }
            Text(detail, style = Type.body.copy(color = Alidade.Ink), maxLines = if (largeText()) 8 else 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 12.dp))
            // Removing a point that ends an imported line would replace that line with a straight one.
            if (i in pinned) Box(Modifier.size(48.dp))
            else RoundIcon(Icons.Close, "Remove point ${i + 1}", {
                set { d -> if (i in PlanMath.pinned(d)) d else d.copy(points = d.points.filterIndexed { j, _ -> j != i }) }
            })
        }
    }
    LegText.notes(legs, straightLegs = legs.any { it.mode == LegMode.STRAIGHT }).forEach { Note(it) }
    if (pinned.isNotEmpty()) Note("Points at the ends of a line from a file can't be removed, so the line is never lost.")
}

/**
 * Legs trace the lines between their points instead of cutting across. A real switch, so it reads as a
 * setting; it names roads only when the walking network, which has them, is there to follow.
 */
@Composable
private fun FollowSwitch(on: Boolean, roads: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .padding(end = 4.dp).testTag("follow-tracks"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (roads) "Follow tracks and roads" else "Follow tracks", style = Type.label, modifier = Modifier.padding(end = 4.dp))
        Switch(checked = on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink), modifier = Modifier.scale(0.82f))
    }
}
