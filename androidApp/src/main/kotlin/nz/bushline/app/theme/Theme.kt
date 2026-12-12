package nz.bushline.app.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Kōkōwai: bark-brown ink on near-neutral paper with a red-ochre accent. Position blue and status
 * green stay conventional; DOC tracks use the map's track red so lists match the map.
 */
object Alidade {
    val Ink = Color(0xFF2A211B)
    val Ink2 = Color(0xFF4C4038)
    val Ink3 = Color(0xFF6B6058)
    val Mist = Color(0xFFE8E5E1)
    val Paper = Color(0xFFFFFFFF)
    val Sheet = Color(0xFFFAF9F7)
    val Plate = Sheet.copy(alpha = 0.95f)
    val Glass = Sheet.copy(alpha = 0.86f)
    val Button = Sheet.copy(alpha = 0.97f)
    val Line = Color(0xFFD7D2CC)
    val Line2 = Color(0xFFE6E2DE)
    val Tint = Color(0xFFEFECE8)
    val Marker = Color(0xFFB5432A)
    val OnMarker = Color(0xFFFFFFFF)
    val MarkerInk = Color(0xFF8E3320)
    val MarkerTint = Color(0xFFF6E6E0)
    val Warn = Color(0xFFFBEEEA)
    // A private route needs its own ink against black Topo roads, red DOC tracks and the blue GPS trail.
    val RouteInk = Color(0xFF70299C)
    val Fix = Color(0xFF1F63C6)
    val FixTint = Color(0xFFE6EEFA)
    val Water = Color(0xFF3D86B8)
    val Good = Color(0xFF0F6B5A)
    val Track = Color(0xFFD8352A)
}

private val Condensed = FontFamily(
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Normal),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Medium),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.SemiBold),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Bold),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Normal, FontStyle.Italic),
)

object Type {
    /** What kind of thing a page is ("DOC hut"), above its title. Sentence case: capitals read as shouting. */
    val eyebrow = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp, color = Alidade.Ink3)
    /** A group heading inside a page body. */
    val section = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 20.sp, color = Alidade.Ink)
    val title =TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 24.sp, color = Alidade.Ink)
    val meta = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, color = Alidade.Ink3)
    val big = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 30.sp, color = Alidade.Ink,
        fontFeatureSettings = "tnum")
    val readout = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 22.sp, color = Alidade.Ink,
        fontFeatureSettings = "tnum")
    val number = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Alidade.Ink, fontFeatureSettings = "tnum")
    val body = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, color = Alidade.Ink2)
    val label = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Alidade.Ink)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = Alidade.Ink3)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 15.sp, color = Alidade.Ink2)
}

@Composable
fun AlidadeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Alidade.Ink, onPrimary = Alidade.Paper, secondary = Alidade.Marker, background = Alidade.Mist,
            surface = Alidade.Plate, onSurface = Alidade.Ink, outline = Alidade.Line,
        ),
        content = content,
    )
}
