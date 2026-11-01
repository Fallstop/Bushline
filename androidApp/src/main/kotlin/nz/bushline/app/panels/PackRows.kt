package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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

/** One installed or downloadable map: name and one line of facts, with its controls at the end. */
@Composable
fun PackRow(
    title: String, detail: String, tag: String,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, style = Type.small)
            }
            trailing?.invoke(this)
        }
        below?.invoke(this)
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
        job.state == DownloadState.CANCELLED -> "Cancelled · partial data kept"
        job.state == DownloadState.FAILED -> job.message ?: "Failed"
        else -> "Paused"
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(job.label.substringBefore(';'), style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$stateText · ${Units.bytes(job.durableBytes)} of ${Units.bytes(job.totalBytes)}", style = Type.small)
        }
        if (running) {
            RoundIcon(Icons.Pause, "Pause download", { actions.pause(job.packId) })
            if (!compact) RoundIcon(Icons.Close, "Cancel download", { actions.cancel(job.packId) })
        } else {
            RoundIcon(Icons.Play, if (job.state == DownloadState.FAILED) "Retry download" else "Resume download", { actions.resume(job.packId) })
            RoundIcon(Icons.Trash, "Discard download", { actions.discard(job.packId) })
        }
    }
    Bar(fraction, if (running) Alidade.Fix else Alidade.Ink3, Modifier.testTag("job-progress").semantics {
        contentDescription = "${(fraction * 100).toInt()}% downloaded"
    })
}

@Composable
fun Bar(fraction: Double, colour: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        drawRoundRect(colour, size = Size(size.width * fraction.toFloat(), size.height), cornerRadius = r)
    }
}
