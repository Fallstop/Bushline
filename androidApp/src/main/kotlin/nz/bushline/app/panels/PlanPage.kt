package nz.bushline.app.panels

import androidx.compose.ui.semantics.semantics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Confirm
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
 * Drawing a route, or measuring one. Taps on the map add points; a leg follows a track when both of
 * its ends are on it, otherwise it is straight and dashed. Measuring is the same, unsaved.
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
                Eyebrow(when { plan.measuring -> "Measure"; existing != null -> "Editing · ${existing.name}"; else -> "Plan a route" })
                if (plan.points.size < 2) Text(if (plan.points.isEmpty()) "Tap the map to start" else "Tap the next point",
                    style = Type.title.copy(color = Alidade.Ink2))
                else Row(verticalAlignment = Alignment.Bottom) {
                    Text(Units.distance(length), style = Type.big)
                    Text("  " + listOfNotNull("${plan.points.size} points", if (length > 0 && followed > 0) "${(followed / length * 100).toInt()}% on tracks" else null)
                        .joinToString(" · "), style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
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
            FollowToggle(plan.follow) { v -> set { it.copy(follow = v) } }
            Box(Modifier.weight(1f))
            if (plan.points.size >= 2) ActionButton(if (plan.measuring) "Keep" else "Save", Icons.Check, primary = true, onClick = {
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
    if (saveFailed) Text("Couldn't save: the device's storage refused it. Your plan is still here.",
        style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 8.dp))
    if (plan.points.isEmpty()) return
    Section("Points")
    plan.points.forEachIndexed { i, p ->
        val leg = legs.getOrNull(i - 1)
        val detail = leg?.let {
            Units.distance(it.length) + " " + if (it.mode == LegMode.FOLLOWS_LINE) "along ${PlanMath.along(it.lineIds, doc)}"
            else if (it.mode == LegMode.IMPORTED) "as imported"
            else if (RoutePlanner.isGap(legs, i - 1)) "gap between parts, not counted"
            else "straight, ${Units.degrees(Geodesy.bearing(plan.points[i - 1], p))}"
        } ?: "Start"
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).background(if (i == 0) Alidade.Ink else Alidade.Tint, CircleShape), contentAlignment = Alignment.Center) {
                Text("${i + 1}", style = Type.number.copy(fontSize = 13.sp, color = if (i == 0) Alidade.Paper else Alidade.Ink))
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(detail, style = Type.label, maxLines = 1)
                Text(grid(p), style = Type.mono)
            }
            // Removing a point that ends an imported line would replace that line with a straight one.
            if (i in pinned) Box(Modifier.size(48.dp))
            else RoundIcon(Icons.Close, "Remove point ${i + 1}", {
                set { d -> if (i in PlanMath.pinned(d)) d else d.copy(points = d.points.filterIndexed { j, _ -> j != i }) }
            })
        }
    }
    if (pinned.isNotEmpty()) Note("Points at the ends of an imported line stay, so the line itself is never lost.")
    if (legs.any { it.mode == LegMode.STRAIGHT }) Note("Dashed legs are straight lines, not paths. Check the ground before you go.")
}

/** "Follow tracks": legs between two points on the same track trace it instead of cutting across. */
@Composable
private fun FollowToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50)).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .background(if (on) Alidade.MarkerTint else Alidade.Tint).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(if (on) Alidade.Marker else Alidade.Line, CircleShape))
        Text("  Follow tracks", style = Type.label.copy(color = if (on) Alidade.MarkerInk else Alidade.Ink2))
    }
}
