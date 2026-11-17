package nz.bushline.app.map

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A generic patch of Topo in the printed maps' inks: a hill's contours, bush, a tarn and a track. It is not
 * the current view: the snapshotter that draws the other previews cannot draw the vector Topo layer.
 */
@Composable
fun TopoSwatch(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun blob(cx: Float, cy: Float, rx: Float, ry: Float, phase: Float): Path = Path().apply {
            for (i in 0..64) {
                val t = i / 64.0 * 2 * PI
                val r = 1 + 0.12 * sin(3 * t + phase) + 0.06 * cos(5 * t + 2 * phase)
                val p = Offset(cx + (rx * r * cos(t)).toFloat(), cy + (ry * r * sin(t)).toFloat())
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            close()
        }
        drawRect(PAPER)
        drawPath(blob(w * 0.22f, h * 0.88f, w * 0.42f, h * 0.55f, 0.7f), BUSH)
        val tarn = blob(w * 0.09f, h * 0.2f, w * 0.07f, h * 0.11f, 2.1f)
        drawPath(tarn, WATER)
        drawPath(tarn, WATER_LINE, style = Stroke(0.7.dp.toPx()))
        for (k in 1..6) {
            // Every fifth contour is an index contour, printed heavier.
            val width = if (k == 5) 1.1.dp.toPx() else 0.6.dp.toPx()
            drawPath(blob(w * 0.64f, h * 0.42f, w * 0.075f * k, h * 0.1f * k, k * 0.4f), CONTOUR, style = Stroke(width))
        }
        val track = Path().apply {
            moveTo(w * 0.02f, h * 0.96f)
            cubicTo(w * 0.3f, h * 0.7f, w * 0.38f, h * 0.48f, w * 0.55f, h * 0.38f)
            cubicTo(w * 0.72f, h * 0.28f, w * 0.85f, h * 0.18f, w * 1.0f, h * 0.06f)
        }
        drawPath(track, Color.Black, style = Stroke(0.9.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 1.5.dp.toPx()))))
    }
}

// The Topo50 style's inks on white paper (toporender/style/topo50).
private val PAPER = Color(0xFFFFFFFF)
private val BUSH = Color(0xFFE1EBC3)
private val WATER = Color(0xFFD1E7F5)
private val WATER_LINE = Color(0xFF008BCA)
private val CONTOUR = Color(0xFFF19100)
