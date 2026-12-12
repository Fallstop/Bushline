package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.BushlineApplication
import nz.bushline.app.map.AreaLook
import nz.bushline.app.map.AreaPicture
import nz.bushline.app.offline.AreaUi
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.tileapi.Point
import kotlin.math.PI
import kotlin.math.cos

@Composable
fun offlineAreas(): OfflineAreas = (LocalContext.current.applicationContext as BushlineApplication).graph.offline

/** Area layer ids in the order a hiker weighs them; "topo" is the vector Topo, the rest are release layers. */
val LAYER_ORDER = listOf("topo", "aerial", "satellite", "elevation", "osm")
fun layerLabel(id: String) = when (id) { "topo" -> "Topo"; "aerial" -> "Aerial"; "satellite" -> "Satellite"; "elevation" -> "Elevation"; "osm" -> "OSM"; else -> id }
fun layerList(ids: Set<String>) = ids.sortedBy { LAYER_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }.joinToString(", ") { layerLabel(it) }

/** A trip can have several maps with the same name and outline. Keep the state first,
 * followed by the layers that distinguish those maps without opening each one. */
internal fun areaFacts(a: AreaUi, layers: String = layerList(a.record.layers)): String {
    val job = a.job
    val state = job?.let { j -> stateWord(j).let { w -> if (look(j) == AreaLook.Running) "Downloading · $w" else w } }
    val size = a.installed?.bytes?.let { Units.bytes(it) }
    val status = if (state == null && a.installed?.needsRepair == true) "Needs repair"
        else a.update?.let { if (it.downloadBytes > 0) "Update · ${Units.bytes(it.downloadBytes)}" else "Update" }
    return listOfNotNull(state ?: size, status, layers.takeIf { it.isNotEmpty() }).joinToString(" · ")
}

/**
 * One area. With [picture], a small map of the place itself (the plain map with hill shading, with the ring on
 * it) leads the row; otherwise a key does: where this area sits among [all] the areas, as the map frames them.
 */
@Composable
fun AreaRow(a: AreaUi, picture: Boolean, all: List<List<Point>>, onOpen: () -> Unit) {
    val running = look(a.job) == AreaLook.Running
    Row(Modifier.fillMaxWidth().testTag("area-${a.id}").heightIn(min = if (picture) 72.dp else 56.dp)
        .clickable(role = Role.Button, onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (picture) AreaPicture(a, 56.dp) else AreaKey(a.record.ring, all, look(a.job))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(a.name, style = Type.label.copy(fontSize = 15.sp), maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis)
            val layers = remember(a.record.layers) { layerList(a.record.layers) }
            val facts = areaFacts(a, layers)
            if (facts.isNotEmpty()) Text(facts, style = Type.small.copy(color = when {
                a.job == null && a.installed?.needsRepair == true -> Alidade.MarkerInk
                a.job?.message != null && look(a.job) == AreaLook.Failed -> Alidade.MarkerInk
                running -> Alidade.Fix
                else -> Alidade.Ink3
            }), maxLines = if (largeText()) 4 else 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.padding(start = 6.dp).size(18.dp))
    }
    HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = if (picture) 70.dp else 46.dp))
}

/** The ring drawn to fit a small box, bare, in the ink the map uses for the area's state; dashed while unfinished. */
@Composable
fun AreaMark(ring: List<Point>, look: AreaLook, size: Dp = 24.dp) {
    val ink = when (look) {
        AreaLook.Ready -> Alidade.Ink; AreaLook.Running, AreaLook.Waiting -> Alidade.Fix
        AreaLook.Failed -> Alidade.MarkerInk; else -> Alidade.Ink3
    }
    Canvas(Modifier.size(size)) {
        val k = cos(ring.sumOf { it.lat } / ring.size * PI / 180)
        val west = ring.minOf { it.lon }
        val north = ring.maxOf { it.lat }
        val w = ((ring.maxOf { it.lon } - west) * k).coerceAtLeast(1e-9)
        val h = (north - ring.minOf { it.lat }).coerceAtLeast(1e-9)
        val inset = 2.dp.toPx()
        val scale = minOf((this.size.width - 2 * inset) / w, (this.size.height - 2 * inset) / h).toFloat()
        val ox = (this.size.width - w.toFloat() * scale) / 2; val oy = (this.size.height - h.toFloat() * scale) / 2
        val path = Path()
        ring.indices.forEach { i ->
            val x = ox + ((ring[i].lon - west) * k * scale).toFloat()
            val y = oy + ((north - ring[i].lat) * scale).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (look == AreaLook.Ready) drawPath(path, ink.copy(alpha = 0.08f))
        val dash = if (look == AreaLook.Ready || look == AreaLook.Running || look == AreaLook.Failed) null
            else PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))
        drawPath(path, ink, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round, pathEffect = dash))
    }
}

/** Every area as a small frame in a 32 dp square, this one in its state's ink and the rest in a hairline grey. */
@Composable
fun AreaKey(ring: List<Point>, all: List<List<Point>>, look: AreaLook) {
    val ink = when (look) {
        AreaLook.Ready -> Alidade.Ink; AreaLook.Running, AreaLook.Waiting -> Alidade.Fix
        AreaLook.Failed -> Alidade.MarkerInk; else -> Alidade.Ink3
    }
    Canvas(Modifier.size(32.dp)) {
        val pts = all.flatten().ifEmpty { ring }
        val k = cos(pts.sumOf { it.lat } / pts.size * PI / 180)
        val w0 = pts.minOf { it.lon * k }; val n0 = pts.maxOf { it.lat }
        val span = maxOf(pts.maxOf { it.lon * k } - w0, n0 - pts.minOf { it.lat }).coerceAtLeast(1e-9)
        val inset = 3.dp.toPx(); val scale = ((size.width - 2 * inset) / span).toFloat()
        val least = 6.dp.toPx()
        fun box(r: List<Point>): Pair<Offset, Size> {
            val x0 = inset + ((r.minOf { it.lon * k } - w0) * scale).toFloat(); val y0 = inset + ((n0 - r.maxOf { it.lat }) * scale).toFloat()
            val w = ((r.maxOf { it.lon * k } - r.minOf { it.lon * k }) * scale).toFloat(); val h = ((r.maxOf { it.lat } - r.minOf { it.lat }) * scale).toFloat()
            // A small area among far-apart ones still shows as a box, centred where it is.
            val ww = maxOf(w, least); val hh = maxOf(h, least)
            return Offset(x0 - (ww - w) / 2, y0 - (hh - h) / 2) to Size(ww, hh)
        }
        all.filter { it !== ring }.forEach { r -> val (o, s) = box(r); drawRect(Alidade.Line, o, s, style = Stroke(1.dp.toPx())) }
        val (o, s) = box(ring)
        drawRect(ink.copy(alpha = 0.18f), o, s)
        drawRect(ink, o, s, style = Stroke(1.6.dp.toPx()))
    }
}

/** A thin progress rule; [fraction] is durable bytes only, so it can step back after a crash. */
@Composable
fun Bar(fraction: Double, colour: Color, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Alidade.Line2, cornerRadius = r)
        drawRoundRect(colour, size = Size(size.width * fraction.toFloat().coerceIn(0f, 1f), size.height), cornerRadius = r)
    }
}
