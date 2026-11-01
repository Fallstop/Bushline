package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.format.Units
import nz.bushline.shared.route.ElevationProfile

/** Single-series elevation profile; [highlight] marks a section as distances along the route. */
@Composable
fun ProfileChart(
    profile: ElevationProfile, modifier: Modifier = Modifier, height: Dp = 120.dp, highlight: ClosedRange<Double>? = null,
    cursor: Double? = null,
) {
    val samples = profile.downsample(240)
    val lo = profile.minElevation
    val span = (profile.maxElevation - lo).coerceAtLeast(10.0)
    Canvas(
        modifier.fillMaxWidth().height(height).padding(vertical = 6.dp).semantics {
            contentDescription = "Elevation profile, ${Units.distance(profile.length)}, " +
                "${Units.number(profile.minElevation)} to ${Units.number(profile.maxElevation)} metres, " +
                "climb ${Units.number(profile.ascent)} metres, descent ${Units.number(profile.descent)} metres"
        },
    ) {
        val x = { d: Double -> (d / profile.length * size.width).toFloat() }
        val y = { e: Double -> (size.height - (e - lo) / span * size.height).toFloat() }
        listOf(0.25f, 0.5f, 0.75f).forEach { f ->
            drawLine(Alidade.Line2, Offset(0f, size.height * f), Offset(size.width, size.height * f), 1f)
        }
        val line = Path().apply { samples.forEachIndexed { i, s -> if (i == 0) moveTo(x(s.distance), y(s.elevation)) else lineTo(x(s.distance), y(s.elevation)) } }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(area, Alidade.Ink.copy(alpha = 0.07f))
        if (highlight != null) {
            drawRect(Alidade.Marker.copy(alpha = 0.16f), Offset(x(highlight.start), 0f),
                androidx.compose.ui.geometry.Size(x(highlight.endInclusive) - x(highlight.start), size.height))
        }
        drawPath(line, Alidade.Ink2, style = Stroke(1.6f * density, join = StrokeJoin.Round))
        if (cursor != null && profile.length > 0) {
            val cx = x(cursor.coerceIn(0.0, profile.length))
            drawLine(Alidade.Fix, Offset(cx, 0f), Offset(cx, size.height), 2f * density)
        }
    }
}
