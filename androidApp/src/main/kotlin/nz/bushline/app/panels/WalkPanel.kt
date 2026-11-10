package nz.bushline.app.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.FollowStatus
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.FollowText
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.SessionState

/**
 * Recording a walk with no route: how far and how long, pause and end, and how fresh the position
 * is. There is nothing to be on or off, so no progress or route status is ever shown.
 */
@Composable
fun ColumnScope.WalkPanel(state: ShellState, live: LiveUi, actions: ShellActions) {
    val ui = live.recording ?: return
    val status = FollowStatusRules.of(ui, live.now)
    val elapsed = FollowText.elapsedMillis(ui, live.now, System.currentTimeMillis())?.let(Formats::duration)
    PeekArea {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Show details") { actions.update { it.cycleDetent() } }
                    .semantics(mergeDescendants = true) { contentDescription = walkSummary(ui, status, elapsed) }.testTag("walk-summary"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { hideFromAccessibility() }) {
                    StatusPill(status)
                    Text(ui.title, style = Type.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                }
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 2.dp).semantics { hideFromAccessibility() }) {
                    Text(Units.distance(ui.walkedMetres), style = Type.big.copy(fontSize = 32.sp, lineHeight = 34.sp))
                    Text(" walked", style = Type.meta, modifier = Modifier.padding(bottom = 4.dp))
                    if (elapsed != null) Text("  ·  $elapsed", style = Type.meta.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(bottom = 4.dp), maxLines = 1)
                }
            }
            PlayPause(ui.state == SessionState.ACTIVE, actions)
        }
        if (ui.recovered) Note("Bushline was closed while recording. Resuming carries on, with the time it was closed left as a gap.")
    }
    EndControls(state, live, actions)
    ui.started?.let { Fact("Started", Formats.time(it.wallTimeMillis)) }
    Freshness(ui, live)
}

private fun walkSummary(ui: RecordingUi, s: FollowStatus, elapsed: String?): String =
    "${ui.title}. ${s.label}. ${Units.distance(ui.walkedMetres)} walked" + (elapsed?.let { " in $it" } ?: "") + "."
