package nz.bushline.app.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanPreview
import nz.bushline.app.shell.PointEdit
import nz.bushline.app.shell.endTitle
import nz.bushline.app.shell.hasOneEnd
import nz.bushline.app.shell.straightMeasure
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedRoute

/** [stacked] gives large text the whole width: beside three buttons a long name would break inside its words. */
@Composable
internal fun PlanHeading(stacked: Boolean, summary: @Composable (Modifier) -> Unit, buttons: @Composable RowScope.() -> Unit) {
    if (stacked) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, content = buttons)
        summary(Modifier.fillMaxWidth())
    } else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        summary(Modifier.weight(1f))
        buttons()
    }
}

/** What is being drawn, and what the next tap on the map does. */
@Composable
internal fun PlanSummary(plan: PlanDraft, preview: PlanPreview, existing: SavedRoute?, placing: Boolean, modifier: Modifier) {
    val edit = plan.editing
    val legs = preview.legs
    Column(modifier.testTag("plan-summary")) {
        if (edit != null) {
            Eyebrow(when (edit.action) {
                PointEdit.Action.Move -> "Move point ${edit.index + 1}"
                PointEdit.Action.InsertAfter -> "Insert after ${edit.index + 1}"
                PointEdit.Action.Select -> "Point ${edit.index + 1} of ${plan.points.size}"
            })
            Text(if (edit.action == PointEdit.Action.Select)
                plan.pointNames[edit.index] ?: Exchange.coordinates(plan.points[edit.index])
            else "Tap the map or search", style = Type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            return@Column
        }
        if (plan.hasOneEnd) {
            Text(plan.endTitle(), style = Type.title, maxLines = if (largeText()) 5 else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() })
            Text(when { placing -> "Placing point…"; plan.arriving -> "Tap the start"; else -> "Tap the next point" }, style = Type.meta)
            return@Column
        }
        Eyebrow(when { plan.measuring -> "Measuring"; existing != null -> "Editing ${plan.name.ifBlank { existing.name }}"; plan.name.isNotBlank() -> plan.name; else -> "Plan a route" })
        if (plan.points.size < 2) Text(when {
            placing -> "Placing point…"
            plan.points.isEmpty() -> "Tap the map to start"
            else -> "Tap the next point"
        }, style = Type.title.copy(color = Alidade.Ink2))
        else {
            val length = remember(legs) { RoutePlanner.length(legs) }
            val info = remember(legs, plan.measuring, plan.points, plan.follow, preview.ready, placing) {
                when {
                    placing -> "Placing point…"
                    !preview.ready -> if (plan.straightMeasure) "Measuring…" else "Finding a path…"
                    legs.any { leg -> leg.runs.any { it.closed } } -> "Section marked closed"
                    plan.measuring -> {
                        val a = plan.points[plan.points.lastIndex - 1]
                        val b = plan.points.last()
                        val metres = Geodesy.distance(a, b)
                        val angle = if (metres > 0.5) Units.degrees(Geodesy.bearing(a, b)) + " true" else "Same point"
                        if (plan.points.size == 2 && !plan.follow) angle else "Last ${Units.distance(metres)} · $angle"
                    }
                    else -> LegText.share(legs) ?: when {
                        legs.all { it.mode == LegMode.STRAIGHT } -> "Straight line"
                        else -> "${plan.points.size} points"
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.Bottom) {
                Text(Units.distance(length), style = Type.big)
                Text(info, style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
    }
}

/**
 * Legs trace the lines between their points instead of cutting across. A real switch, so it reads as a
 * setting; it names roads only when the walking network, which has them, is there to follow.
 */
@Composable
internal fun FollowSwitch(on: Boolean, roads: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .padding(end = 4.dp).testTag("follow-tracks"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (roads) "Tracks & roads" else "Follow tracks", style = Type.label, modifier = Modifier.padding(end = 4.dp))
        Switch(checked = on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = Alidade.Ink), modifier = Modifier.scale(0.82f))
    }
}
