package nz.bushline.app.shell

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.map.MapBridge
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import kotlin.math.roundToInt

/** The bitmap stays in its map source. Only the four numbered handles are
 * Compose touch targets, so the map behind them stays pannable and zoomable. */
@Composable
internal fun ImageHandles(fit: ImageAdjustment) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(fit) {
        val changed: () -> Unit = { tick++ }
        MapBridge.projectionChanged = changed
        onDispose {
            if (MapBridge.projectionChanged === changed) MapBridge.projectionChanged = null
            fit.endDrag(cancelled = true)
        }
    }
    val points = fit.points
    val pixels = remember(points, tick, viewport) {
        val project = MapBridge.project ?: return@remember emptyList()
        val coords = DoubleArray(8) { i -> points[i / 2].let { if (i % 2 == 0) it.lat else it.lon } }
        val xy = DoubleArray(8)
        project(coords,xy)
        if (xy.any { !it.isFinite() }) return@remember emptyList()
        List(4) { i -> Offset(xy[i * 2].toFloat(), xy[i * 2 + 1].toFloat()) }
    }
    val current by rememberUpdatedState(pixels)
    var dragging by remember(fit) { mutableIntStateOf(-1) }
    val ink = if (fit.invalid) Alidade.Marker else Alidade.Ink
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        Canvas(Modifier.fillMaxSize()) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(),4.dp.toPx()))
            pixels.forEachIndexed { i, a ->
                val b = pixels[(i + 1) % 4]
                drawLine(Color.White, a, b, 3.dp.toPx())
                drawLine(ink, a, b, 1.5.dp.toPx(), pathEffect = dash)
            }
        }
        pixels.forEachIndexed { i, p ->
            if (dragging != i && (p.x !in 0f..viewport.width.toFloat() || p.y !in 0f..viewport.height.toFloat())) return@forEachIndexed
            key(i) {
                val active = i == fit.selected || i == dragging
                Box(Modifier
                    .offset { IntOffset(p.x.roundToInt() - 24.dp.roundToPx(), p.y.roundToInt() - 24.dp.roundToPx()) }
                    .size(48.dp).testTag("image-corner-$i")
                    .semantics { contentDescription = "Corner ${i+1} of 4" }
                    .clickable(enabled = !fit.saving, role = Role.Button, onClickLabel = "Enter coordinates") { fit.select(i) }
                    .pointerInput(fit, i) {
                        var at = Offset.Zero
                        detectDragGestures(
                            onDragStart = { at = current[i]; dragging = i; fit.beginDrag() },
                            onDragCancel = { fit.endDrag(cancelled = true); dragging = -1 },
                            onDragEnd = { fit.endDrag(); dragging = -1 },
                        ) { change, delta ->
                            change.consume()
                            at += delta
                            MapBridge.fromScreen?.invoke(PointF(at.x,at.y))?.let { fit.move(i,it) }
                        }
                    }, contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(if (active) 32.dp else 26.dp)
                        .background(if (active) Alidade.Marker else ink, CircleShape)
                        .border(2.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                        InstrumentText {
                            Text("${i+1}", style = Type.number.copy(color = Color.White, fontSize = 14.sp, lineHeight = 16.sp),
                                modifier = Modifier.clearAndSetSemantics {})
                        }
                    }
                }
            }
        }
    }
}
