package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.route.ElevationProfile

/**
 * What a profile chart draws, from any height source: covered [runs] of (distance, height), the
 * stretches with no heights, and where one part ends and the next begins. Nothing is drawn between runs.
 */
data class ProfileSeries(
    val length: Double,
    val runs: List<List<Pair<Double, Double>>>,
    val gaps: List<ClosedRange<Double>> = emptyList(),
    val partStarts: List<Double> = emptyList(),
) {
    val min: Double? = runs.flatten().minOfOrNull { it.second }
    val max: Double? = runs.flatten().maxOfOrNull { it.second }

    companion object {
        fun of(p: DemProfile, buckets: Int = 360) = ProfileSeries(p.length, p.runs(buckets), p.gaps.map { it.from..it.to }, p.partStarts)

        /** Heights a file carried, part by part; a part without a height at every point is a gap. */
        fun ofParts(parts: List<List<LatLon>>): ProfileSeries? {
            var offset = 0.0
            val runs = ArrayList<List<Pair<Double, Double>>>(); val gaps = ArrayList<ClosedRange<Double>>(); val starts = ArrayList<Double>()
            parts.filter { it.size >= 2 }.forEachIndexed { i, part ->
                if (i > 0) starts += offset
                val length = nz.bushline.shared.geo.Polyline.length(part)
                val p = ElevationProfile.from(part)
                if (p == null) gaps += offset..offset + length else runs += p.downsample(360).map { offset + it.distance to it.elevation }
                offset += length
            }
            return ProfileSeries(offset, runs, gaps, starts).takeIf { runs.isNotEmpty() }
        }
    }
}

/** Single-series elevation profile; [highlight] marks a section as distances along the route. */
@Composable
fun ProfileChart(
    profile: ElevationProfile, modifier: Modifier = Modifier, height: Dp = 120.dp, highlight: ClosedRange<Double>? = null,
    cursor: Double? = null,
) {
    val series = remember(profile) { ProfileSeries(profile.length, listOf(profile.downsample(240).map { it.distance to it.elevation })) }
    // The old cursor marked your position, which is [you] here.
    ProfileChart(series, modifier, height, highlight = highlight, you = cursor)
}

/**
 * A profile you can scrub: touching or dragging along it reports the distance under the finger to
 * [onScrub], and [cursor] draws as an ochre rule. [you] is your place along it while following,
 * fix blue when [youTrusted] and grey when it is only the last match.
 */
@Composable
fun ProfileChart(
    series: ProfileSeries, modifier: Modifier = Modifier, height: Dp = 132.dp, cursor: () -> Double? = { null },
    you: Double? = null, youTrusted: Boolean = true, highlight: ClosedRange<Double>? = null,
    elevationAt: (Double) -> Double? = { null }, onScrub: ((Double) -> Unit)? = null,
    description: String = "Elevation profile",
    /** What TalkBack says for the point under the mark, as the readout shows it. */
    readout: (Double) -> String = { Units.distance(it) },
) {
    val measurer = rememberTextMeasurer()
    val scrub by rememberUpdatedState(onScrub)
    val lo = series.min ?: return
    val span = ((series.max ?: lo) - lo).coerceAtLeast(10.0)
    var input = modifier.fillMaxWidth().height(height).padding(vertical = 6.dp).semantics {
        contentDescription = description
        // TalkBack can move along the profile with the volume keys or swipes, as with a slider.
        if (onScrub != null && series.length > 0) {
            val at = cursor() ?: 0.0
            progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..series.length.toFloat(), 20)
            stateDescription = readout(at)
            setProgress { target -> scrub?.invoke(target.toDouble().coerceIn(0.0, series.length)); true }
        }
    }
    val gutter = remember(series) {
        maxOf(measurer.measure("${Units.number(series.max ?: lo)} m", Type.small).size.width, measurer.measure("${Units.number(lo)} m", Type.small).size.width)
    }
    val along = { px: Float, width: Int, density: Float ->
        val left = gutter + 6 * density
        ((px - left) / (width - left) * series.length).coerceIn(0.0, series.length)
    }
    if (onScrub != null && series.length > 0) input = input
        .pointerInput(series) { detectTapGestures { o -> scrub?.invoke(along(o.x, size.width, density)) } }
        .pointerInput(series) {
            detectHorizontalDragGestures { change, _ -> change.consume(); scrub?.invoke(along(change.position.x, size.width, density)) }
        }
    Canvas(input) {
        val text = Type.small.copy(color = Alidade.Ink3)
        val top = measurer.measure("${Units.number(series.max ?: lo)} m", text)
        val bottom = measurer.measure("${Units.number(lo)} m", text)
        // Height labels sit in their own gutter so the line never runs through them.
        val left = maxOf(top.size.width, bottom.size.width) + 6.dp.toPx()
        val plotW = size.width - left
        val plotH = size.height - 14.dp.toPx()
        val x = { d: Double -> (left + d / series.length * plotW).toFloat() }
        val y = { e: Double -> (plotH - (e - lo) / span * plotH * 0.9 - plotH * 0.05).toFloat() }
        listOf(0.25f, 0.5f, 0.75f).forEach { f -> drawLine(Alidade.Line2, Offset(left, plotH * f), Offset(size.width, plotH * f), 1f) }
        drawLine(Alidade.Line, Offset(left, plotH), Offset(size.width, plotH), 1f)
        if (highlight != null) drawRect(Alidade.Marker.copy(alpha = 0.12f), Offset(x(highlight.start), 0f),
            Size(x(highlight.endInclusive) - x(highlight.start), plotH))
        series.gaps.forEach { g -> hatch(x(g.start), x(g.endInclusive), plotH) }
        series.partStarts.forEach { d ->
            drawLine(Alidade.Ink3, Offset(x(d), 0f), Offset(x(d), plotH), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
        }
        series.runs.forEach { run ->
            val line = Path().apply { run.forEachIndexed { i, (d, e) -> if (i == 0) moveTo(x(d), y(e)) else lineTo(x(d), y(e)) } }
            val area = Path().apply { addPath(line); lineTo(x(run.last().first), plotH); lineTo(x(run.first().first), plotH); close() }
            drawPath(area, Alidade.Ink.copy(alpha = 0.07f))
            drawPath(line, Alidade.Ink2, style = Stroke(1.6f * density, join = StrokeJoin.Round))
        }
        drawText(top, topLeft = Offset(left - 4.dp.toPx() - top.size.width, y(series.max ?: lo) - top.size.height / 2f))
        drawText(bottom, topLeft = Offset(left - 4.dp.toPx() - bottom.size.width, y(lo) - bottom.size.height / 2f))
        val end = measurer.measure(Units.distance(series.length), text)
        drawText(end, topLeft = Offset(size.width - end.size.width, plotH + 1.dp.toPx()))
        drawText(measurer, "0", Offset(left, plotH + 1.dp.toPx()), text)
        val toX = { d: Double -> x(d.coerceIn(0.0, series.length)) }
        cursor()?.let { mark(toX(it), elevationAt(it)?.let(y), plotH, Alidade.Marker) }
        you?.let { mark(toX(it), elevationAt(it)?.let(y), plotH, if (youTrusted) Alidade.Fix else Alidade.Ink3) }
    }
}

private fun DrawScope.hatch(from: Float, to: Float, h: Float) {
    if (to <= from) return
    drawRect(Alidade.Tint, Offset(from, 0f), Size(to - from, h))
    val step = 6.dp.toPx()
    clipRect(from, 0f, to, h) {
        var s = from - h
        while (s < to) { drawLine(Alidade.Line, Offset(s, h), Offset(s + h, 0f), 1f); s += step }
    }
}

private fun DrawScope.mark(cx: Float, cy: Float?, h: Float, colour: Color) {
    drawLine(colour, Offset(cx, 0f), Offset(cx, h), 2.dp.toPx())
    if (cy != null) {
        drawCircle(Color.White, 6.dp.toPx(), Offset(cx, cy))
        drawCircle(colour, 4.dp.toPx(), Offset(cx, cy))
    }
}
