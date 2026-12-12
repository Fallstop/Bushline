package nz.bushline.app.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.TrueHeading
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.map.ScaleRuler
import nz.bushline.shared.tracking.SessionState
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.round

private const val PX_PER_DEGREE = 3.4f

/**
 * Instrument faces keep their proportions like a printed compass: text inside them grows only to 130%,
 * since past that the readout covers the tape it reads. Every value is also spoken, and the Position
 * page shows the same figures at the full text size.
 */
@Composable
fun InstrumentText(content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, 1.3f)), content = content)
}

private val CARDINAL_WORDS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

/** "23 degrees, north-east": TalkBack reads "023° NE" as digits and letters. */
fun spokenBearing(deg: Double): String {
    val d = Geodesy.normalizeDegrees(deg)
    return "${d.roundToInt() % 360} degrees, ${CARDINAL_WORDS[(d / 45.0).roundToInt() % 8]}"
}
private val BezelShape = RoundedCornerShape(14.dp)

/**
 * The heading tape: the map's bearing against true north, with the phone's own heading as an orange
 * lubber mark on the same scale, corrected to true north. A pure instrument; [CompassButton] beside
 * it holds the controls.
 */
@Composable
fun Bezel(bearing: () -> Double, heading: () -> TrueHeading?, modifier: Modifier = Modifier) {
    // Camera and compass change far more often than what the bezel shows; each part reads only the
    // derived value it needs, so a pan costs nothing and a turn redraws the tape without recomposing.
    val latestBearing by rememberUpdatedState(bearing)
    val latestHeading by rememberUpdatedState(heading)
    val deg = remember { derivedStateOf(structuralEqualityPolicy()) { Geodesy.normalizeDegrees(latestBearing()) } }
    val mark = remember { derivedStateOf(structuralEqualityPolicy()) { latestHeading() } }
    val spokenState = remember {
        derivedStateOf(structuralEqualityPolicy()) {
            "Compass. Map faces ${spokenBearing(deg.value)} true." +
                (mark.value?.let { " Phone points ${spokenBearing(it.degrees)} true" + if (it.reliable) "." else ", unreliable." } ?: "")
        }
    }
    val face = remember {
        derivedStateOf(structuralEqualityPolicy()) {
            val h = mark.value
            val d = h?.degrees ?: deg.value
            ReadoutFace(Units.degrees(d) + if (h?.reliable == false) "?" else "", Geodesy.cardinal(d), compass = h != null)
        }
    }
    // Read here, not inside the semantics block, so composition sees the change.
    val spoken = spokenState.value
    Box(
        modifier.height(48.dp).shadow(6.dp, BezelShape, ambientColor = Alidade.Ink.copy(alpha = 0.25f))
            .background(Alidade.Sheet, BezelShape).border(1.dp, Alidade.Ink.copy(alpha = 0.12f), BezelShape).clip(BezelShape)
            .testTag("bezel").clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.TopCenter,
    ) {
        InstrumentText {
            val measurer = rememberTextMeasurer()
            Canvas(Modifier.fillMaxSize()) { drawTape(measurer, deg.value.toFloat(), mark.value) }
            Readout { face.value }
        }
    }
}

/**
 * The needle island left of the tape. It points at north on screen and is filled ink while the
 * map turns with the phone. Tapping returns a rotated map to north, or turns heading-up on and off.
 */
@Composable
fun CompassButton(bearing: () -> Double, headingUp: Boolean, recording: SessionState?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val latestBearing by rememberUpdatedState(bearing)
    val deg = remember { derivedStateOf(structuralEqualityPolicy()) { Geodesy.normalizeDegrees(latestBearing()) } }
    val rotatedState = remember {
        derivedStateOf(structuralEqualityPolicy()) { deg.value.takeIf { it > 0.5 && it < 359.5 }?.let(::spokenBearing) }
    }
    val rotatedTo = rotatedState.value
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.size(48.dp).shadow(6.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.25f))
            .background(if (headingUp) Alidade.Ink else Alidade.Sheet, shape).border(1.dp, Alidade.Ink.copy(alpha = 0.12f), shape)
            .clip(shape)
            // Said as "North up, Map orientation, button, double-tap to turn the map with the phone".
            .clickable(role = Role.Button, onClickLabel = if (headingUp || rotatedTo != null) "return to north up" else "turn the map with the phone",
                onClick = onClick)
            .semantics {
                contentDescription = "Map orientation"
                stateDescription = when {
                    headingUp -> "Heading up"
                    rotatedTo != null -> "Map rotated to $rotatedTo"
                    else -> "North up"
                }
            }.testTag("compass"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.North, null, tint = if (headingUp) Color.White else Alidade.Ink,
            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = -deg.value.toFloat() })
        if (recording != null) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp).size(9.dp)
                .background(if (recording == SessionState.ACTIVE) Alidade.Marker else Alidade.Ink3, CircleShape)
                .border(1.5.dp, if (headingUp) Alidade.Ink else Alidade.Sheet, CircleShape).testTag("rec-dot"))
        }
    }
}

private data class ReadoutFace(val degrees: String, val cardinal: String, val compass: Boolean)

@Composable
private fun Readout(face: () -> ReadoutFace) {
    val (degrees, cardinal, compass) = face()
    val bg = if (compass) Alidade.Marker else Alidade.Ink
    Box(Modifier.padding(top = 4.dp).background(bg, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(
            buildAnnotatedString {
                append(degrees)
                // Full strength: at 78% the cardinal fell to 4.0:1 on the ochre, under AA for 10 sp text.
                withStyle(Type.eyebrow.toSpanStyle().copy(color = if (compass) Alidade.OnMarker else Color.White, fontSize = 10.sp)) {
                    append(" $cardinal")
                }
            },
            style = Type.readout.copy(color = if (compass) Alidade.OnMarker else Color.White, fontSize = 17.sp, lineHeight = 19.sp),
        )
    }
}

private fun DrawScope.drawTape(measurer: TextMeasurer, heading: Float, mark: TrueHeading?) {
    // On narrow maps leave room for labels on both sides of the heading.
    // Ticks and the phone marker always share the same scale.
    val ppd = minOf(PX_PER_DEGREE * density, size.width / 80f).coerceAtLeast(density)
    val cx = size.width / 2
    val span = (size.width / 2 / ppd).toInt() + 10
    val start = floor((heading - span) / 5f).toInt() * 5
    val label = TextStyle(fontSize = 10.sp, color = Alidade.Ink2)
    var d = start
    while (d <= heading + span) {
        val x = cx + (d - heading) * ppd
        val n = ((d % 360) + 360) % 360
        val major = n % 15 == 0
        val h = (if (major) 10 else 5) * density
        drawLine(if (major) Alidade.Ink else Alidade.Ink3, Offset(x, size.height), Offset(x, size.height - h), (if (major) 1.5f else 1f) * density)
        val text = when (n) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> if (n % 30 == 0) "$n" else null }
        if (text != null && x in 0f..size.width && abs(x - cx) > 40 * density) {
            val style = if (text.length == 1) label.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Alidade.Ink) else label
            val layout = measurer.measure(text, style)
            val half = layout.size.width / 2f
            if (x - half >= 2 * density && x + half <= size.width - 2 * density) {
                drawText(layout, topLeft = Offset(x - half, size.height - 12 * density - layout.size.height))
            }
        }
        d += 5
    }
    mark?.let { drawLubber(it, heading, ppd, cx) }
    val fade = 18 * density
    drawRect(Brush.horizontalGradient(listOf(Alidade.Sheet, Color.Transparent), 0f, fade), size = size.copy(width = fade))
    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Alidade.Sheet), size.width - fade, size.width),
        topLeft = Offset(size.width - fade, 0f), size = size.copy(width = fade))
}

/** The phone's heading as an orange mark; pinned to the tape's end with a chevron when off-scale. */
private fun DrawScope.drawLubber(h: TrueHeading, mapBearing: Float, ppd: Float, cx: Float) {
    val delta = ((h.degrees - mapBearing + 540) % 360 - 180).toFloat()
    val x = cx + delta * ppd
    val edge = 14 * density
    val y = size.height
    if (x < edge || x > size.width - edge) {
        val ex = if (x < edge) edge else size.width - edge
        val dir = if (x < edge) -1 else 1
        val p = Path().apply { moveTo(ex + dir * 5 * density, y - 9 * density); lineTo(ex - dir * 2 * density, y - 15 * density); lineTo(ex - dir * 2 * density, y - 3 * density); close() }
        drawPath(p, Alidade.Marker)
        return
    }
    val tri = Path().apply { moveTo(x, y - 13 * density); lineTo(x - 6 * density, y); lineTo(x + 6 * density, y); close() }
    if (h.reliable) drawPath(tri, Alidade.Marker) else drawPath(tri, Alidade.Marker, style = Stroke(1.6f * density))
}

private const val MIN_MAJOR_SPACING_DP = 56.0

// Steps of about 0.25% in scale. Metres per pixel drifts with latitude during a pan; quantised, the ruler
// redraws only when its ticks would move by about a pixel, while each frame of a zoom crosses several steps.
private const val SCALE_LOG_STEP = 0.0025

private fun quantisedScale(mpp: Double): Double = exp(round(ln(mpp) / SCALE_LOG_STEP) * SCALE_LOG_STEP)

private val RulerLabel = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Alidade.Ink2)

/**
 * The sheet's top edge, ruled at true ground distance for the current zoom: the baseplate of the
 * Alidade. [metersPerPixel] must be per physical pixel, the unit Canvas draws in.
 */
@Composable
fun RulerEdge(metersPerPixel: () -> Double?, modifier: Modifier = Modifier) {
    val latest by rememberUpdatedState(metersPerPixel)
    val scale = remember { derivedStateOf(structuralEqualityPolicy()) { latest()?.let(::quantisedScale) } }
    val minSpacing = MIN_MAJOR_SPACING_DP * LocalDensity.current.density
    val step by remember(minSpacing) {
        derivedStateOf(structuralEqualityPolicy()) { scale.value?.let { ScaleRuler.majorStep(it, minSpacing) } }
    }
    val description = step?.let { "Scale ruler, major ticks every ${Units.rulerLabel(it.toDouble())}" } ?: "Scale unavailable"
    InstrumentText { Ruler({ scale.value }, description, modifier) }
}

@Composable
private fun Ruler(scale: () -> Double?, description: String, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier.height(26.dp).testTag("ruler").semantics { contentDescription = description }) {
        val mpp = scale() ?: return@Canvas
        val ticks = ScaleRuler.ticks(mpp, size.width.toDouble(), minMajorSpacing = MIN_MAJOR_SPACING_DP * density)
        // Long labels at country scale would run into each other; a label that would touch the last one is skipped.
        var lastRight = Float.NEGATIVE_INFINITY
        ticks.forEachIndexed { i, t ->
            val x = t.offset.toFloat()
            drawLine(if (t.major) Alidade.Ink else Alidade.Ink3, Offset(x, 0f), Offset(x, (if (t.major) 9 else 5) * density),
                (if (t.major) 1.5f else 1f) * density)
            t.label?.let {
                val layout = measurer.measure(it, RulerLabel)
                val left = (if (i == 0) x else x - layout.size.width / 2).coerceAtMost(size.width - layout.size.width)
                if (left >= lastRight + 8 * density) {
                    drawText(layout, topLeft = Offset(left, 11 * density))
                    lastRight = left + layout.size.width
                }
            }
        }
    }
}
