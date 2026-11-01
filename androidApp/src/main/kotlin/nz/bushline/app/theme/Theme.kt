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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp

/** Alidade tokens, carried over from the Alidade prototype; see docs/alidade-design.md. */
object Alidade {
    val Ink = Color(0xFF13222E)
    val Ink2 = Color(0xFF3D4E59)
    val Ink3 = Color(0xFF5F6E77)
    val Mist = Color(0xFFE4EAE7)
    val Paper = Color(0xFFFFFFFF)
    val Plate = Color(0xF2F6F9F8)
    val Glass = Color(0xDBF6F9F8)
    val Line = Color(0xFFCBD5D2)
    val Line2 = Color(0xFFE2E8E5)
    val Tint = Color(0xFFEEF2F0)
    val Marker = Color(0xFFE8590C)
    val MarkerInk = Color(0xFFA63D06)
    val Fix = Color(0xFF1F63C6)
    val Water = Color(0xFF3D86B8)
    val Good = Color(0xFF0F6B5A)
    val Warn = Color(0xFFFFF4EC)
}

private val Condensed = FontFamily(
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Normal),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Medium),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.SemiBold),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Bold),
    Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Normal, FontStyle.Italic),
)

object Type {
    val eyebrow = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 1.4.sp, color = Alidade.Ink3)
    val title = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 22.sp, color = Alidade.Ink)
    val readout = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 22.sp, color = Alidade.Ink,
        fontFeatureSettings = "tnum")
    val number = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Alidade.Ink, fontFeatureSettings = "tnum")
    val body = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, color = Alidade.Ink2)
    val label = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Alidade.Ink)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = Alidade.Ink3)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 15.sp, color = Alidade.Ink2)
    val tab = TextStyle(fontFamily = Condensed, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 1.1.sp,
        textAlign = TextAlign.Center)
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
