package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.shared.offline.AreaGeometry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.BushlineApplication
import nz.bushline.app.offline.AreaUi
import nz.bushline.app.offline.JobPhase
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.tileapi.Point
import kotlin.math.cos
import kotlin.math.PI

/** Outlines of the areas on this phone while Offline maps is open (decision 9: not a map overlay to manage). */
@Composable
fun areaOutlines(route: nz.bushline.app.shell.Route): String {
    val ui by offlineAreas().state.collectAsStateWithLifecycle()
    val shown = when (route) {
        nz.bushline.app.shell.Route.Offline, nz.bushline.app.shell.Route.NewArea -> ui.areas
        is nz.bushline.app.shell.Route.Area -> ui.areas.filter { it.id == route.id }
        else -> emptyList()
    }
    if (shown.isEmpty()) return nz.bushline.app.map.AlidadeStyle.EMPTY
    return remember(shown.map { it.id to it.record.ring }) {
        """{"type":"FeatureCollection","features":[${shown.joinToString(",") { AreaGeometry.outlineFeature(it.record.ring, it.id) }}]}"""
    }
}

@Composable
fun offlineAreas(): OfflineAreas = (LocalContext.current.applicationContext as BushlineApplication).graph.offline

/** Release layer ids in the order a hiker weighs them. */
val LAYER_ORDER = listOf("topo50", "aerial", "satellite", "osm")
fun layerLabel(id: String) = when (id) { "topo50" -> "Topo50"; "aerial" -> "Aerial"; "satellite" -> "Satellite"; "osm" -> "OSM"; else -> id }
fun layerList(ids: Set<String>) = ids.sortedBy { LAYER_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }.joinToString(", ") { layerLabel(it) }

/** One area: its outline as a mark, a name, one line of facts, and its download state under it. */
@Composable
fun ColumnScope.AreaRow(a: AreaUi, offline: OfflineAreas, controls: Boolean = true, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("area-${a.id}")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onOpen).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AreaMark(a.record.ring)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(a.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(areaFacts(a), style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            a.update?.let { Flag(if (it.downloadBytes > 0) "Update · ${Units.bytes(it.downloadBytes)}" else "Update") }
            Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.padding(start = 6.dp).size(18.dp))
        }
        if (a.job != null && controls) Box(Modifier.padding(start = 44.dp, bottom = 10.dp)) { Column { JobLine(a, offline) } }
    }
    HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
}

/** The running download keeps its controls at the top of the page; its row just says how far it is. */
fun areaFacts(a: AreaUi): String {
    val j = a.job
    if (j != null && j.phase == JobPhase.Running && j.totalBytes > 0) return "${if (j.update) "Updating" else "Downloading"} · ${(j.doneBytes * 100 / j.totalBytes)}%"
    val i = a.installed ?: return layerList(a.record.layers)
    return "${Units.bytes(i.bytes)} · ${layerList(a.record.layers)}"
}

/** The ring drawn to fit a small tile, so each area is recognisable by its shape. */
@Composable
fun AreaMark(ring: List<Point>, size: androidx.compose.ui.unit.Dp = 32.dp) {
    Canvas(Modifier.size(size).background(Alidade.Tint, RoundedCornerShape(10.dp))) {
        val k = cos(ring.sumOf { it.lat } / ring.size * PI / 180)
        val xs = ring.map { it.lon * k }; val ys = ring.map { -it.lat }
        val w = (xs.max() - xs.min()).coerceAtLeast(1e-9); val h = (ys.max() - ys.min()).coerceAtLeast(1e-9)
        val inset = this.size.minDimension * 0.22f
        val scale = minOf((this.size.width - 2 * inset) / w, (this.size.height - 2 * inset) / h).toFloat()
        val ox = (this.size.width - w.toFloat() * scale) / 2; val oy = (this.size.height - h.toFloat() * scale) / 2
        val path = Path()
        ring.indices.forEach { i ->
            val o = Offset(ox + ((xs[i] - xs.min()) * scale).toFloat(), oy + ((ys[i] - ys.min()) * scale).toFloat())
            if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        path.close()
        drawPath(path, Alidade.Ink.copy(alpha = 0.10f))
        drawPath(path, Alidade.Ink, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))
    }
}

/** Durable progress only: an unsynced tail is never counted, so the bar can step back after a crash. */
@Composable
fun ColumnScope.JobLine(a: AreaUi, offline: OfflineAreas, compact: Boolean = false) {
    val job = a.job ?: return
    val fraction = if (job.totalBytes > 0) (job.doneBytes.toDouble() / job.totalBytes).coerceIn(0.0, 1.0) else 0.0
    val of = if (job.totalBytes > 0) " · ${Units.bytes(job.doneBytes)} of ${Units.bytes(job.totalBytes)}" else ""
    val verb = if (job.update) "Updating" else "Downloading"
    val text = when (job.phase) {
        JobPhase.Running -> "$verb · ${(fraction * 100).toInt()}%$of"
        JobPhase.Queued -> "Queued after the current download"
        JobPhase.Starting -> job.message ?: "Starting…"
        JobPhase.WaitingForNetwork -> job.message ?: "Waiting for a connection$of"
        JobPhase.Paused -> "Paused$of"
        JobPhase.Cancelled -> "Stopped · ${Units.bytes(job.doneBytes)} kept"
        JobPhase.Failed -> job.message ?: "Download failed"
    }
    val active = job.phase in setOf(JobPhase.Running, JobPhase.Queued, JobPhase.Starting, JobPhase.WaitingForNetwork)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (compact) Text(a.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text, style = Type.small.copy(color = if (job.phase == JobPhase.Failed) Alidade.MarkerInk else Alidade.Ink3), maxLines = 2)
        }
        if (active) {
            RoundIcon(Icons.Pause, "Pause download of ${a.name}", { offline.pause(a.id) })
            if (!compact) RoundIcon(Icons.Close, "Stop download of ${a.name}", { offline.cancel(a.id) })
        } else {
            RoundIcon(Icons.Play, (if (job.phase == JobPhase.Failed) "Retry" else "Resume") + " download of ${a.name}", { offline.resume(a.id) })
            if (!compact) RoundIcon(Icons.Trash, "Discard download of ${a.name}", { offline.discard(a.id) })
        }
    }
    if (job.totalBytes > 0 || job.phase == JobPhase.Running) {
        Bar(fraction, if (job.phase == JobPhase.Running) Alidade.Fix else Alidade.Ink3, Modifier.padding(top = 2.dp).testTag("job-progress").semantics {
            contentDescription = "${(fraction * 100).toInt()}% downloaded"
        })
    }
}

@Composable
fun Bar(fraction: Double, colour: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        drawRoundRect(colour, size = Size(size.width * fraction.toFloat(), size.height), cornerRadius = r)
    }
}
