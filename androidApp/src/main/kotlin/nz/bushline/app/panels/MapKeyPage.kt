package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.theme.Alidade

/** A field reference for the instruments and Bushline's own map overlays. */
@Composable
internal fun ColumnScope.MapKeyPage(nav: PageNav) {
    PeekArea { Header("Map key", "Bushline’s instruments and markings", nav) }

    Section("Reading the map")
    Key({ tape() }, "Direction", "The middle tick shows which way the map faces. Ticks are 5° apart. Bearings increase clockwise from true north.")
    Key({ arrow() }, "Phone heading", "The orange number and triangle follow your phone. A ? means low confidence. Tap the north arrow to reset a rotated map. Tap from north up to turn with your phone.")
    Key({ ruler() }, "Distance", "The ruler shows ground distance near the map centre. From home, tap it to measure a line or close an outline to measure area. Drag it to move the panel.")

    Section("Your trips")
    Key({ line(Alidade.RouteInk) }, "Route", "The solid purple line follows the planned or imported route. A line alone doesn’t tell you whether there’s a path on the ground.")
    Key({ line(Alidade.RouteInk, dashed = true) }, "Straight section", "Purple dashes connect two points directly. Check the ground between them.")
    Key({ line(Alidade.RouteInk.copy(alpha = 0.45f)) }, "Marked closed", "A faded section is marked closed in the route data. Check current access and alerts.")
    Key({ line(Alidade.Fix) }, "Recorded walk", "Blue shows recorded positions. A gap can mean a pause or lost signal.")
    Key({ drawCircle(Color.White, 8f, Offset(16f, 16f)); drawCircle(Alidade.Marker, 6f, Offset(16f, 16f)) }, "Saved place", "Tap an orange dot to open the place and its notes.")

    Section("DOC overlays")
    Key({ tracks() }, "Tracks", "Zoom in for red walking tracks, dashed tramping tracks and dotted routes. Tap a line to check its grade.")
    Key({ sites() }, "Huts and campsites", "A dark dot marks a hut. A tent marks a campsite. Tap either for details.")
    Note("Choose which DOC markings appear in Map layers. Topo also has symbols printed into the map itself.")
}

@Composable
private fun Key(symbol: DrawScope.() -> Unit, title: String, text: String) {
    Legend({ scale(density, pivot = Offset.Zero) { symbol() } }, title, text)
}

private fun DrawScope.tape() {
    for (x in 1..31 step 5) drawLine(Alidade.Ink, Offset(x.toFloat(), 26f),
        Offset(x.toFloat(), if (x == 16) 10f else 19f), if (x == 16) 2f else 1f)
}

private fun DrawScope.arrow() {
    drawPath(Path().apply { moveTo(16f, 6f); lineTo(24f, 24f); lineTo(8f, 24f); close() }, Alidade.Marker)
}

private fun DrawScope.ruler() {
    drawLine(Alidade.Ink, Offset(2f, 9f), Offset(30f, 9f), 1.5f)
    for (x in 2..30 step 7) drawLine(Alidade.Ink, Offset(x.toFloat(), 9f),
        Offset(x.toFloat(), if (x % 2 == 0) 22f else 14f), 1.4f)
}

private fun DrawScope.line(ink: Color, dashed: Boolean = false) {
    val path = Path().apply { moveTo(2f, 25f); cubicTo(10f, 25f, 19f, 8f, 30f, 8f) }
    drawPath(path, Color.White, style = Stroke(7f, cap = StrokeCap.Round))
    drawPath(path, ink, style = Stroke(3.6f, cap = StrokeCap.Round,
        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4f, 6f)) else null))
}

private fun DrawScope.tracks() {
    drawLine(Alidade.Track, Offset(4f, 8f), Offset(28f, 8f), 2f)
    drawLine(Alidade.Track, Offset(4f, 16f), Offset(28f, 16f), 2f,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 3f)))
    for (x in 4..28 step 4) drawCircle(Alidade.Track, 1.2f, Offset(x.toFloat(), 24f))
}

private fun DrawScope.sites() {
    drawCircle(Alidade.Ink, 3.6f, Offset(9f, 11f))
    val tent = Path().apply { moveTo(20f, 10f); lineTo(27f, 23f); lineTo(13f, 23f); close() }
    drawPath(tent, Alidade.Ink, style = Stroke(1.7f))
    drawPath(Path().apply { moveTo(17f, 23f); lineTo(20f, 18f); lineTo(23f, 23f) }, Alidade.Ink)
}
