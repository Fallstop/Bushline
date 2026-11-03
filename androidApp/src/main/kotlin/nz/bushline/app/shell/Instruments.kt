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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
import nz.bushline.shared.tracking.SessionState
import kotlin.math.abs
import kotlin.math.floor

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
    val deg = Geodesy.normalizeDegrees(bearing())
    val heading = heading()
    Box(
        modifier.height(48.dp).shadow(6.dp, BezelShape, ambientColor = Alidade.Ink.copy(alpha = 0.25f))
            .background(Alidade.Sheet, BezelShape).border(1.dp, Alidade.Ink.copy(alpha = 0.12f), BezelShape).clip(BezelShape)
            .testTag("bezel").clearAndSetSemantics {
                contentDescription = "Compass. Map faces ${spokenBearing(deg)} true." +
                    (heading?.let { " Phone points ${spokenBearing(it.degrees)} true" + if (it.reliable) "." else ", unreliable." } ?: "")
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        InstrumentText {
            val measurer = rememberTextMeasurer()
            Canvas(Modifier.fillMaxSize()) { drawTape(measurer, deg.toFloat(), heading) }
            Readout(heading?.degrees ?: deg, heading)
        }
    }
}

/**
 * The needle island left of the tape. It points at north on screen and is filled ink while the
 * map turns with the phone. Tapping returns a rotated map to north, or turns heading-up on and off.
 */
@Composable
fun CompassButton(bearing: () -> Double, headingUp: Boolean, recording: SessionState?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val deg = Geodesy.normalizeDegrees(bearing())
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.size(48.dp).shadow(6.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.25f))
            .background(if (headingUp) Alidade.Ink else Alidade.Sheet, shape).border(1.dp, Alidade.Ink.copy(alpha = 0.12f), shape)
            .clip(shape)
            // Said as "North up, Map orientation, button, double-tap to turn the map with the phone".
            .clickable(role = Role.Button, onClickLabel = if (headingUp || (deg > 0.5 && deg < 359.5)) "return to north up" else "turn the map with the phone",
                onClick = onClick)
            .semantics {
                contentDescription = "Map orientation"
                stateDescription = when {
                    headingUp -> "Heading up"
                    deg > 0.5 && deg < 359.5 -> "Map rotated to ${spokenBearing(deg)}"
                    else -> "North up"
                }
            }.testTag("compass"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.North, null, tint = if (headingUp) Color.White else Alidade.Ink, modifier = Modifier.size(22.dp).rotate(-deg.toFloat()))
        if (recording != null) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp).size(9.dp)
                .background(if (recording == SessionState.ACTIVE) Alidade.Marker else Alidade.Ink3, CircleShape)
                .border(1.5.dp, if (headingUp) Alidade.Ink else Alidade.Sheet, CircleShape).testTag("rec-dot"))
        }
    }
}

@Composable
private fun Readout(degrees: Double, heading: TrueHeading?) {
    val compass = heading != null
    val bg = if (compass) Alidade.Marker else Alidade.Ink
    Box(Modifier.padding(top = 4.dp).background(bg, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(
            buildAnnotatedString {
                append(Units.degrees(degrees) + if (compass && heading?.reliable == false) "?" else "")
                // Full strength: at 78% the cardinal fell to 4.0:1 on the ochre, under AA for 10 sp text.
                withStyle(Type.eyebrow.toSpanStyle().copy(color = if (compass) Alidade.OnMarker else Color.White, fontSize = 10.sp)) {
                    append(" " + Geodesy.cardinal(degrees))
                }
            },
            style = Type.readout.copy(color = if (compass) Alidade.OnMarker else Color.White, fontSize = 17.sp, lineHeight = 19.sp),
        )
    }
}

private fun DrawScope.drawTape(measurer: TextMeasurer, heading: Float, mark: TrueHeading?) {
    val ppd = PX_PER_DEGREE * density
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
        if (text != null && abs(x - cx) > 40 * density) {
            val style = if (text.length == 1) label.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Alidade.Ink) else label
            val layout = measurer.measure(text, style)
            drawText(layout, topLeft = Offset(x - layout.size.width / 2, size.height - 12 * density - layout.size.height))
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

/**
 * The sheet's top edge, ruled at true ground distance for the current zoom: the baseplate of the
 * Alidade. [metersPerPixel] must be per physical pixel, the unit Canvas draws in.
 */
@Composable
fun RulerEdge(metersPerPixel: () -> Double?, modifier: Modifier = Modifier) {
    InstrumentText { Ruler(metersPerPixel(), modifier) }
}

@Composable
private fun Ruler(metersPerPixel: Double?, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 10.sp, color = Alidade.Ink2)
    val step = metersPerPixel?.let { nz.bushline.shared.map.ScaleRuler.majorStep(it, MIN_MAJOR_SPACING_DP * androidx.compose.ui.platform.LocalDensity.current.density) }
    Canvas(modifier.height(26.dp).testTag("ruler").semantics {
        contentDescription = step?.let { "Scale ruler, major ticks every ${Units.rulerLabel(it.toDouble())}" } ?: "Scale unavailable"
    }) {
        val mpp = metersPerPixel ?: return@Canvas
        val ticks = nz.bushline.shared.map.ScaleRuler.ticks(mpp, size.width.toDouble(), minMajorSpacing = MIN_MAJOR_SPACING_DP * density)
        // Long labels at country scale would run into each other; a label that would touch the last one is skipped.
        var lastRight = Float.NEGATIVE_INFINITY
        ticks.forEachIndexed { i, t ->
            val x = t.offset.toFloat()
            drawLine(if (t.major) Alidade.Ink else Alidade.Ink3, Offset(x, 0f), Offset(x, (if (t.major) 9 else 5) * density),
                (if (t.major) 1.5f else 1f) * density)
            t.label?.let {
                val layout = measurer.measure(it, style)
                val left = (if (i == 0) x else x - layout.size.width / 2).coerceAtMost(size.width - layout.size.width)
                if (left >= lastRight + 8 * density) {
                    drawText(layout, topLeft = Offset(left, 11 * density))
                    lastRight = left + layout.size.width
                }
            }
        }
    }
}
