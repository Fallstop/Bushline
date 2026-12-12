package nz.bushline.app.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import nz.bushline.app.offline.AreaJobUi
import nz.bushline.app.offline.AreaUi
import nz.bushline.app.offline.JobPhase
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.offline.TimeLeft

/** "42% · 61.2 of 145.2 MB · 3 min left": time left only once [TimeLeft] has measured a steady rate. */
fun jobText(job: AreaJobUi, secondsLeft: Long?): String {
    val of = if (job.totalBytes > 0) "${Units.bytes(job.doneBytes)} of ${Units.bytes(job.totalBytes)}" else null
    val pct = "${percent(job)}%".takeIf { job.totalBytes > 0 }
    return when (job.phase) {
        JobPhase.Running -> listOfNotNull(pct ?: "Starting", of, secondsLeft?.let { TimeLeft.text(it) }).joinToString(" · ")
        JobPhase.Queued -> "Queued after the current download"
        JobPhase.Starting -> listOfNotNull("Starting", pct).joinToString(" · ")
        JobPhase.WaitingForUnmetered -> listOfNotNull("Waiting for an unmetered network", pct).joinToString(" · ")
        JobPhase.WaitingForNetwork -> listOfNotNull("Waiting for a connection", pct).joinToString(" · ")
        JobPhase.Paused -> listOfNotNull("Paused", pct, of).joinToString(" · ")
        JobPhase.Cancelled -> "Stopped · ${Units.bytes(job.doneBytes)} kept"
        JobPhase.Failed -> job.message ?: "Didn't finish"
    }
}

/** Seconds left for a running download, sampled every second so a stall goes quiet instead of going stale. */
@Composable
fun rememberSecondsLeft(a: AreaUi): Long? {
    val job by rememberUpdatedState(a.job)
    val clock = remember(a.id) { TimeLeft() }
    var left by remember(a.id) { mutableStateOf<Long?>(null) }
    LaunchedEffect(a.id) {
        while (true) {
            val j = job
            left = if (j?.phase == JobPhase.Running && j.totalBytes > 0) clock.sample(System.nanoTime(), j.doneBytes, j.totalBytes)
                else { clock.reset(); null }
            delay(1000)
        }
    }
    return left
}

/**
 * A download in one tight line: the area's name, how far it has got and the controls within reach, over a
 * thin rule. Pause and Stop while it runs or waits; Resume (or Retry) and Discard once it has stopped.
 */
@Composable
fun DownloadLine(a: AreaUi, offline: OfflineAreas, showName: Boolean = true) {
    val job = a.job ?: return
    val left = rememberSecondsLeft(a)
    val active = job.phase in setOf(JobPhase.Running, JobPhase.Queued, JobPhase.Starting, JobPhase.WaitingForNetwork, JobPhase.WaitingForUnmetered)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (showName) Text(a.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(jobText(job, left), maxLines = if (largeText()) 4 else 2, overflow = TextOverflow.Ellipsis,
                style = Type.small.copy(color = when (job.phase) { JobPhase.Failed -> Alidade.MarkerInk; JobPhase.Running -> Alidade.Ink; else -> Alidade.Ink3 }))
        }
        if (active) {
            RoundIcon(Icons.Pause, "Pause download of ${a.name}", { offline.pause(a.id) })
            RoundIcon(Icons.Close, "Stop download of ${a.name}", { offline.cancel(a.id) })
        } else {
            RoundIcon(Icons.Play, (if (job.phase == JobPhase.Failed) "Retry" else "Resume") + " download of ${a.name}", { offline.resume(a.id) })
            RoundIcon(Icons.Trash, "Discard download of ${a.name}", { offline.discard(a.id) })
        }
    }
    if (job.totalBytes > 0) {
        val fraction = job.doneBytes.toDouble() / job.totalBytes
        Bar(fraction, if (job.phase == JobPhase.Running) Alidade.Fix else Alidade.Ink3, Modifier.padding(top = 4.dp, bottom = 2.dp).testTag("job-progress")
            .semantics { contentDescription = "${percent(job)}% downloaded" }, height = 3.dp)
    }
}

/** The moment a download lands: one line, then the page settles back to its list. */
@Composable
fun FinishedLine(a: AreaUi) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Check, null, tint = Alidade.Fix, modifier = Modifier.size(20.dp))
        Text("${a.name} is ready" + (a.installed?.let { " · ${Units.bytes(it.bytes)}" } ?: ""), style = Type.label,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
    }
}

/** Distinguish the area size from the transfer before the user chooses Download. */
internal fun mapReuseText(total: Long, transfer: Long): String? =
    if (transfer > 0 && total > transfer) "${Units.bytes(total)} map · ${Units.bytes(total - transfer)} already on this phone" else null

/** The bar counts transferred bytes. A layer also includes tiles promoted out of the browsing cache. */
@Composable
fun LayerLines(fill: AreaFill, job: AreaJobUi?) {
    if (job == null || fill.pieces.isEmpty()) return
    val includesSaved = job.totalBytes > 0 && fill.layers.sumOf { it.total } > job.totalBytes
    Section(if (includesSaved) "Layers · includes saved data" else "Map layers")
    val running = job.phase == JobPhase.Running
    val now = fill.current?.layer
    fill.layers.filter { it.layer.isNotEmpty() }.forEach { l ->
        val arriving = running && l.layer == now
        val figure = when {
            l.finished -> Units.bytes(l.total)
            l.done > 0 -> "${Units.bytes(l.done)} of ${Units.bytes(l.total)}"
            else -> Units.bytes(l.total)
        }
        val spoken = "${layerLabel(l.layer)}, " + when { l.finished -> "in, $figure"; arriving -> "arriving, $figure"; else -> "to come, $figure" }
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).semantics(mergeDescendants = true) { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                if (l.finished) Icon(Icons.Check, null, tint = Alidade.Ink, modifier = Modifier.size(16.dp))
            }
            Text(layerLabel(l.layer), style = Type.label.copy(color = if (arriving || l.finished) Alidade.Ink else Alidade.Ink3),
                modifier = Modifier.padding(start = 8.dp).width(84.dp))
            if (arriving) Bar(l.fraction, Alidade.Fix, Modifier.weight(1f).padding(end = 10.dp), height = 3.dp) else Spacer(Modifier.weight(1f))
            Text(figure, style = Type.number.copy(color = if (arriving) Alidade.Ink else Alidade.Ink3))
        }
    }
}
