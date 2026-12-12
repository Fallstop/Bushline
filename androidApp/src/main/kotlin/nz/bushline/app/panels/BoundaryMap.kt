package nz.bushline.app.panels

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.update
import nz.bushline.app.map.MapBridge
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.offline.DrawnBoundary
import nz.bushline.shared.tileapi.Point
import kotlin.math.roundToInt

/** Leave the surface between corners to MapLibre, including two-finger gestures.
 * Keep a drag local until release. The draft only holds ground coordinates. */
@Composable
internal fun BoundaryMap(shape: DrawnBoundary, offline: OfflineAreas) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val changed: () -> Unit = { tick++ }
        MapBridge.projectionChanged = changed
        onDispose { if (MapBridge.projectionChanged === changed) MapBridge.projectionChanged = null }
    }
    val n = shape.points.size
    val coords = remember(shape) {
        DoubleArray(2 * n) { i -> shape.points[i / 2].let { if (i % 2 == 0) it.lat else it.lon } }
    }
    val pixels = remember(coords, tick, viewport) {
        if (n == 0 || MapBridge.project == null) emptyList()
        else {
            val xy = DoubleArray(coords.size)
            MapBridge.project?.invoke(coords, xy)
            List(n) { i -> Offset(xy[i * 2].toFloat(), xy[i * 2 + 1].toFloat()) }
        }
    }
    var drag by remember(shape) { mutableStateOf<Pair<Int, Offset>?>(null) }
    val current by rememberUpdatedState(pixels)
    val path = remember(pixels, drag) { pixels.mapIndexed { i, p -> drag?.takeIf { it.first == i }?.second ?: p } }
    val invalid = drag == null && n >= 3 && shape.problem != null
    val ink = if (invalid) Alidade.MarkerInk else Alidade.Ink

    Box(Modifier.fillMaxSize().testTag("draw-boundary").onSizeChanged { viewport = it }) {
        Canvas(Modifier.fillMaxSize()) {
            if (path.isEmpty()) return@Canvas
            val edges = Path().apply {
                moveTo(path[0].x, path[0].y)
                for (i in 1 until path.size) lineTo(path[i].x, path[i].y)
            }
            if (path.size >= 3) {
                if (!invalid) {
                    val shade = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                        addPath(edges)
                        close()
                    }
                    drawPath(shade, Alidade.Ink.copy(alpha = .25f))
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                drawLine(Color.White, path.last(), path.first(), 4.dp.toPx())
                drawLine(ink, path.last(), path.first(), 2.dp.toPx(), pathEffect = dash)
            }
            drawPath(edges, Color.White, style = Stroke(5.dp.toPx(), join = StrokeJoin.Round))
            drawPath(edges, ink, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
            path.forEachIndexed { i, p ->
                val r = if (drag?.first == i) 11.dp else 7.dp
                drawCircle(Color.White, r.toPx() + 2.dp.toPx(), p)
                drawCircle(ink, r.toPx(), p)
                if (i != 0) drawCircle(Color.White, (r - 3.dp).toPx(), p)
            }
        }
        path.forEachIndexed { i, p ->
            if (drag?.first != i && (p.x !in 0f..viewport.width.toFloat() || p.y !in 0f..viewport.height.toFloat())) return@forEachIndexed
            key(i) {
                Box(Modifier
                    .offset { IntOffset(p.x.roundToInt() - 24.dp.roundToPx(), p.y.roundToInt() - 24.dp.roundToPx()) }
                    .size(48.dp)
                    .testTag("area-vertex-$i")
                    .semantics { contentDescription = "Corner ${i + 1} of $n" }
                    .clickable(role = Role.Button, onClickLabel = "Remove corner") {
                        offline.draft.update { d -> d?.edit { it.remove(i) } }
                    }
                    .pointerInput(shape, i) {
                        detectDragGestures(
                            onDragStart = { drag = i to current[i] },
                            onDragCancel = { drag = null },
                            onDragEnd = {
                                val xy = drag?.second
                                drag = null
                                val at = xy?.let { MapBridge.fromScreen?.invoke(PointF(it.x, it.y)) }
                                if (at != null) offline.draft.update { d -> d?.edit { it.move(i, Point(at.lon, at.lat)) } }
                            },
                        ) { change, delta ->
                            change.consume()
                            drag = i to ((drag?.second ?: current[i]) + delta)
                        }
                    }
                )
            }
        }
    }
}
