package nz.bushline.app.theme

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color

/** Stroke icons drawn from the same path data as the Alidade prototype's SVG symbols. */
object Icons {
    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    private fun icon(name: String, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach {
            addPath(
                pathData = PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

    val Layers = icon("layers", "M12 3 2.5 8 12 13l9.5-5L12 3Z", "M2.5 12.5 12 17.5l9.5-5", "M2.5 16.5 12 21.5l9.5-5")
    val Plus = icon("plus", "M12 5v14M5 12h14")
    val Minus = icon("minus", "M5 12h14")
    val North = icon("north", "M12 2.5 17 20l-5-3.2L7 20 12 2.5Z")
    val Map = icon("map", "M9 4 3 6.5v13.5L9 17.5l6 2.5 6-2.5V4L15 6.5 9 4Z", "M9 4v13.5", "M15 6.5V20")
    val Pack = icon("pack", "M12 3v11m0 0-4-4m4 4 4-4", "M4 15v3.5A2.5 2.5 0 0 0 6.5 21h11a2.5 2.5 0 0 0 2.5-2.5V15")
    val Measure = icon("ruler", "M3 15 15 3l6 6L9 21Z", "M6 12l3 3M9 9l2 2M12 6l3 3")
    val Route = icon("route", circle(6f, 18f, 2.5f), circle(18f, 6f, 2.5f), "M8.5 18H15a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7h6.5")
    val Sky = icon("sky", circle(12f, 12f, 9f), circle(12f, 12f, 4.5f), circle(16f, 7f, 1.2f), circle(7f, 14f, 1.2f))
    val Profile = icon("profile", "M2.5 19.5h19M2.5 15L9 5l5 8 3-4 4.5 6")
    val Back = icon("back", "M15 5l-7 7 7 7")
    val Close = icon("close", "M6 6l12 12M18 6 6 18")
    val Chevron = icon("chev", "M6 15l6-6 6 6")
    val Hut = icon("hut", "M3 11 12 4l9 7v9H3v-9Z", "M10 20v-5h4v5")
    val Tent = icon("tent", "M2.5 20 12 4l9.5 16h-19Z", "M9.5 20 12 15l2.5 5")
    val Frame = icon("frame", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5", circle(12f, 12f, 2f))
    val Notices = icon("notices", "M6.5 3h8l3.5 3.5V21h-11.5V3Z", "M14.5 3v3.5H18", "M9.5 11h5M9.5 14.5h5M9.5 18h3")
    val Info = icon("info", circle(12f, 12f, 9f), "M12 11v6M12 7.5v.5")
    val Locate = icon("locate", circle(12f, 12f, 6.5f), circle(12f, 12f, 1.6f), "M12 2v3.5M12 18.5V22M2 12h3.5M18.5 12H22")
    val Pause = icon("pause", "M8.5 5v14M15.5 5v14")
    val Play = icon("play", "M7 5l12 7-12 7V5Z")
    val Stop = icon("stop", "M6.5 6.5h11v11h-11z")
    val Trash = icon("trash", "M4 7h16M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13")
    val Download = icon("download", "M12 3v12m0 0-4.5-4.5M12 15l4.5-4.5", "M4 19.5h16")
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7.5")
    val Search = icon("search", circle(10.5f, 10.5f, 6.5f), "M15.5 15.5 20 20")
    val Menu = icon("menu", "M4 7h16M4 12h16M4 17h16")
    val Pin = icon("pin", "M12 21s-6.5-6.2-6.5-11a6.5 6.5 0 0 1 13 0c0 4.8-6.5 11-6.5 11Z", circle(12f, 10f, 2.3f))
    val Next = icon("next", "M9 5l7 7-7 7")
    val Redo = icon("redo", "M15 14l5-5-5-5", "M20 9H9.5a5.5 5.5 0 0 0 0 11H13")
    val Undo = icon("undo", "M9 14 4 9l5-5", "M4 9h10.5a5.5 5.5 0 0 1 0 11H11")
    val Share = icon("share", "M12 3v12", "M7.5 7.5 12 3l4.5 4.5", "M5 12v6.5A2.5 2.5 0 0 0 7.5 21h9a2.5 2.5 0 0 0 2.5-2.5V12")
    val Copy = icon("copy", "M8.5 8.5h11v11h-11z", "M15.5 8.5v-4h-11v11h4")
    val Walk = icon("walk", circle(13.5f, 4.5f, 1.8f), "M10 21l2-6 3 3v3", "M8 11l3-3h3l2 4 3 1", "M11 8l-1.5 5.5L12 15")
    val Edit = icon("edit", "M4 20h4L19 9l-4-4L4 16v4Z", "M13.5 6.5l4 4")
    val Image = icon("image", "M3.5 5.5h17v13h-17z", circle(8.5f, 10f, 1.6f), "M20.5 15.5 15 11l-7 7.5")
    /** Books on a shelf, one leaning: the Library, where everything you keep lives. */
    val Library = icon("library", "M4.5 4h3.5v16H4.5z", "M10 4h3.5v16H10z", "M15.6 5.3l3.2-.8 3.2 14.6-3.2.8z", "M4.5 8h3.5M10 8h3.5")
    val More = icon("more", circle(5.5f, 12f, 0.9f), circle(12f, 12f, 0.9f), circle(18.5f, 12f, 0.9f))
    val Swap = icon("swap", "M7 4v16m0 0-3.5-3.5M7 20l3.5-3.5", "M17 20V4m0 0-3.5 3.5M17 4l3.5 3.5")
    val NoSignal = icon("no-signal", "M5 20v-3", "M10 20v-6", "M15 20v-6", "M20 20V7", "M3.5 3.5l17 17")
    /** Leaves Bushline for a web page. */
    val External = icon("external", "M14 4h6v6", "M20 4l-8.5 8.5", "M18 14v4.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 4 18.5v-11A1.5 1.5 0 0 1 5.5 6H10")
    val Watch = icon("watch", circle(12f, 12f, 6f), "M9 6.8 9.6 3h4.8l.6 3.8", "M9 17.2l.6 3.8h4.8l.6-3.8", "M12 9.5V12l1.7 1.2")
    val Alert = icon("alert", "M12 3.5 2.5 20h19L12 3.5Z", "M12 10v4.5M12 17.4v.2")
    val Satellite = icon("satellite", "M13 7l4 4-6 6-4-4 6-6Z", "M15 5l2-2 4 4-2 2", "M5 15l-2 2 4 4 2-2", "M14.5 19.5a5 5 0 0 0 5-5")
}
