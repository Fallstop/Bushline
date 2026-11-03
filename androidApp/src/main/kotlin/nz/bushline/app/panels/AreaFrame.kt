package nz.bushline.app.panels

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.update
import nz.bushline.app.map.MapBridge
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.offline.AreaGeometry
import nz.bushline.shared.tileapi.Point
import kotlin.math.roundToInt

/**
 * The area being chosen, drawn over the map. It is the visible map ("this view") while the sheet
 * rests at Peek; dragging a corner or raising the sheet fixes it where it is, since a sheet rising
 * over the map must not shrink the area. Moving or zooming the map under it changes
 * the area. Only the corners take touches, so the map stays fully usable inside and around it.
 */
@Composable
fun AreaFrame(top: Dp, bottom: Dp, camera: CameraReadout?, follow: Boolean) {
    val d = LocalDensity.current
    val offline = offlineAreas()
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    Box(Modifier.fillMaxSize().onSizeChanged { box = it }) {
        if (box.width == 0) return@Box
        val margin = with(d) { 20.dp.toPx() }
        val min = with(d) { 72.dp.toPx() }
        // Clears the credit and locate row that rides on the sheet's top edge.
        val above = with(d) { 76.dp.toPx() }
        val topLimit = with(d) { top.toPx() }
        val w = box.width.toFloat(); val h = box.height.toFloat()
        val bottomPx = with(d) { bottom.toPx() }
        val view = Rect(margin, topLimit + margin, w - margin, maxOf(h - bottomPx - above, topLimit + margin + min))
        val reach = Rect(0f, topLimit, w, view.bottom)
        var rect by remember(box) { mutableStateOf(view) }
        // The drag coroutine outlives compositions; the sheet can move the reachable area meanwhile.
        val reachNow by rememberUpdatedState(reach)
        var adjusted by remember(box) { mutableStateOf(false) }
        // The sheet arrives from a taller page, so a tall inset before it has ever been Peek-sized is
        // the opening transition; after that, a tall inset means the user raised it.
        var seenPeek by remember(box) { mutableStateOf(false) }
        val peekSized = bottomPx <= h * 0.45f
        LaunchedEffect(follow, peekSized) {
            if (peekSized) seenPeek = true
            if (!follow || (seenPeek && !peekSized)) adjusted = true
        }
        LaunchedEffect(view, adjusted) { if (!adjusted && (peekSized || !seenPeek)) rect = view }
        var ring by remember { mutableStateOf<List<Point>?>(null) }
        LaunchedEffect(rect, camera) { ringOf(rect)?.let { r -> ring = r; offline.draft.update { it?.copy(ring = r) } } }

        Canvas(Modifier.fillMaxSize().testTag("area-frame").semantics {
            contentDescription = "Area to download" + (ring?.let { ", " + AreaGeometry.label(AreaGeometry.size(it)) } ?: "") +
                ". Move the map to change it."
            customActions = listOf(1.25f to "Make area larger", 0.8f to "Make area smaller").map { (k, label) ->
                CustomAccessibilityAction(label) { adjusted = true; rect = scaled(rect, k, min, reach); true }
            }
        }) {
            drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(0f, 0f, size.width, size.height)); addRect(rect) },
                Alidade.Ink.copy(alpha = 0.22f))
            drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(3.5.dp.toPx()))
            drawRect(Alidade.Ink, rect.topLeft, rect.size, style = Stroke(1.5.dp.toPx()))
            val arm = 22.dp.toPx()
            corners(rect).forEach { (c, dx, dy) ->
                val path = Path().apply { moveTo(c.x + dx * arm, c.y); lineTo(c.x, c.y); lineTo(c.x, c.y + dy * arm) }
                drawPath(path, Color.White, style = Stroke(8.dp.toPx(), cap = StrokeCap.Round))
                drawPath(path, Alidade.Ink, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        ring?.let { r ->
            Text(AreaGeometry.label(AreaGeometry.size(r)), style = Type.number.copy(fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp)),
                modifier = Modifier.offset { IntOffset((rect.left + 10.dp.toPx()).roundToInt(), (rect.top + 10.dp.toPx()).roundToInt()) }
                    .background(Alidade.Plate, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp))
        }
        val handle = 56.dp
        val half = with(d) { (handle / 2).toPx() }
        corners(rect).forEachIndexed { i, (c, _, _) ->
            Box(Modifier.offset { IntOffset((c.x - half).roundToInt(), (c.y - half).roundToInt()) }.size(handle)
                .semantics { contentDescription = "Resize area, ${CORNER_NAMES[i]} corner" }
                .pointerInput(i, box) {
                    detectDragGestures { change, delta ->
                        change.consume()
                        adjusted = true
                        rect = resize(rect, i, delta, min, reachNow)
                    }
                })
        }
    }
}

private val CORNER_NAMES = listOf("top left", "top right", "bottom right", "bottom left")

/** Corner, and the directions its bracket arms point into the frame. */
private fun corners(r: Rect) = listOf(
    Triple(r.topLeft, 1f, 1f), Triple(r.topRight, -1f, 1f), Triple(r.bottomRight, -1f, -1f), Triple(r.bottomLeft, 1f, -1f),
)

private fun resize(r: Rect, corner: Int, delta: Offset, min: Float, limit: Rect): Rect {
    var (l, t, rt, b) = listOf(r.left, r.top, r.right, r.bottom)
    if (corner == 0 || corner == 3) l = (l + delta.x).coerceIn(limit.left, maxOf(limit.left, rt - min))
    else rt = (rt + delta.x).coerceIn(l + min, maxOf(l + min, limit.right))
    if (corner == 0 || corner == 1) t = (t + delta.y).coerceIn(limit.top, maxOf(limit.top, b - min))
    else b = (b + delta.y).coerceIn(t + min, maxOf(t + min, limit.bottom))
    return Rect(l, t, rt, b)
}

/** Grows or shrinks the frame about its centre, kept within [limit] and no smaller than [min]. */
private fun scaled(r: Rect, k: Float, min: Float, limit: Rect): Rect {
    val w = (r.width * k).coerceIn(min, limit.width); val h = (r.height * k).coerceIn(min, maxOf(min, limit.height))
    val cx = r.center.x.coerceIn(limit.left + w / 2, limit.right - w / 2)
    val cy = r.center.y.coerceIn(limit.top + h / 2, maxOf(limit.top + h / 2, limit.bottom - h / 2))
    return Rect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
}

/** The frame's corners through the map's own projection, so a rotated map gives the true ground quad. */
private fun ringOf(r: Rect): List<Point>? {
    val from = MapBridge.fromScreen ?: return null
    return runCatching {
        listOf(r.topLeft, r.topRight, r.bottomRight, r.bottomLeft).map { o ->
            val p = from(PointF(o.x, o.y))
            Point(((p.lon + 540) % 360) - 180, p.lat.coerceIn(-85.0, 85.0))
        }
    }.getOrNull()
}
