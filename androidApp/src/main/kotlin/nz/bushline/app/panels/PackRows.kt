package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.download.DownloadState
import nz.bushline.app.pack.JobUi
import nz.bushline.app.shell.PackActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.pack.PackManifest

/** A short display name: the publisher's coverage label up to its first qualifier. */
fun packTitle(m: PackManifest): String = m.coverageLabel.substringBefore(';').trim().ifEmpty { m.packId }

/** One installed or downloadable pack: title, one line of facts, then its actions. */
@Composable
fun PackRow(title: String, detail: String, tag: String, actions: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp).testTag(tag)) {
        Text(title, style = Type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = Type.small)
        actions?.let { ActionRow { it() } }
    }
    HorizontalDivider(color = Alidade.Line2)
}

/** Durable progress only: an unsynced tail is never counted, so the bar can step back after a crash. */
@Composable
fun ColumnScope.JobRow(job: JobUi, actions: PackActions, compact: Boolean = false) {
    val fraction = if (job.totalBytes > 0) (job.durableBytes.toDouble() / job.totalBytes).coerceIn(0.0, 1.0) else 0.0
    val running = job.live
    val stateText = when {
        running -> "Downloading"
        job.state == DownloadState.CANCELLED -> "Cancelled · partial data kept until discarded"
        job.state == DownloadState.FAILED -> job.message ?: "Failed"
        else -> "Paused"
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (compact) "Downloading pack" else job.label.substringBefore(';'), style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$stateText · ${Units.bytes(job.durableBytes)} of ${Units.bytes(job.totalBytes)}", style = Type.small)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(8.dp).padding(vertical = 1.dp).testTag("job-progress").semantics {
        contentDescription = "${(fraction * 100).toInt()}% downloaded"
    }) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        drawRoundRect(if (running) Alidade.Fix else Alidade.Ink3, size = Size(size.width * fraction.toFloat(), size.height), cornerRadius = r)
    }
    if (compact) return
    ActionRow {
        if (running) {
            ActionButton("Pause", Icons.Pause, onClick = { actions.pause(job.packId) })
            ActionButton("Cancel", Icons.Close, onClick = { actions.cancel(job.packId) })
        } else {
            ActionButton(if (job.state == DownloadState.FAILED) "Retry" else "Resume", Icons.Play, primary = true, onClick = { actions.resume(job.packId) })
            ActionButton("Discard", Icons.Trash, onClick = { actions.discard(job.packId) })
        }
    }
}
