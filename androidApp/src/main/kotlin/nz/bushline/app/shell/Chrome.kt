package nz.bushline.app.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy

private val GlassShape = RoundedCornerShape(14.dp)

fun Modifier.glass(shape: androidx.compose.ui.graphics.Shape = GlassShape) =
    this.shadow(4.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.15f), spotColor = Alidade.Ink.copy(alpha = 0.15f))
        .background(Alidade.Glass, shape)
        .border(BorderStroke(1.dp, Alidade.Ink.copy(alpha = 0.12f)), shape)

@Composable
fun GlassIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, iconRotation: Float = 0f) {
    Box(
        modifier.size(48.dp).glass().clip(GlassShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Alidade.Ink, modifier = Modifier.size(22.dp).rotate(iconRotation)) }
}

/** GNSS chip | heading tape | north button | layers — one 48 dp row. */
@Composable
fun TopBezel(
    bearing: Double,
    layersOpen: Boolean,
    onGnss: () -> Unit,
    onCompass: () -> Unit,
    onLayers: () -> Unit,
    modifier: Modifier = Modifier,
    gnssLabel: String = "GNSS",
    gnss: Readout = Readout("off", "Location is off"),
    compass: Readout? = null,
    onTape: () -> Unit = {},
) {
    Row(modifier.fillMaxWidth().height(48.dp).testTag("bezel"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            Modifier.width(60.dp).height(48.dp).glass().clip(GlassShape).clickable(role = Role.Button, onClick = onGnss)
                .semantics(mergeDescendants = true) { contentDescription = "${gnss.description.trimEnd('.')}. Open satellite view." },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(gnssLabel, style = Type.number.copy(fontSize = 13.sp, color = if (gnssLabel == "REC") Alidade.MarkerInk else Alidade.Ink))
            Text(gnss.value, style = Type.mono.copy(fontSize = 10.5.sp, color = if (gnss.alert) Alidade.MarkerInk else Alidade.Fix), maxLines = 1)
        }
        HeadingTape(bearing, compass, onTape, Modifier.weight(1f).height(48.dp).glass().clip(GlassShape))
        val deg = Geodesy.normalizeDegrees(bearing)
        GlassIconButton(
            Icons.North,
            if (deg < 0.5 || deg > 359.5) "Map is north up" else "Map rotated ${Units.degrees(deg)}. Reset to north up.",
            onCompass, iconRotation = -deg.toFloat(),
        )
        GlassIconButton(Icons.Layers, "Map layers", onLayers, Modifier.semantics { stateDescription = if (layersOpen) "Open" else "Closed" })
    }
}

@Composable
fun MapControls(onZoomIn: () -> Unit, onZoomOut: () -> Unit, onLocate: () -> Unit, locateLabel: String, locating: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.width(48.dp).testTag("controls").glass().clip(GlassShape)) {
        ControlCell(Icons.Plus, "Zoom in", onZoomIn)
        HorizontalDivider(color = Alidade.Line2)
        ControlCell(Icons.Minus, "Zoom out", onZoomOut)
        HorizontalDivider(color = Alidade.Line2)
        ControlCell(Icons.Locate, locateLabel, onLocate, tint = if (locating) Alidade.Fix else Alidade.Ink)
    }
}

@Composable
private fun ControlCell(icon: ImageVector, description: String, onClick: () -> Unit, tint: Color = Alidade.Ink) {
    Box(
        Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp)) }
}

/** Source credit in the map's corner; the whole chip opens the full credits and licences. */
@Composable
fun AttributionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Show sources and licences", onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Map data: $text. Show sources and licences." },
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text, style = Type.small.copy(fontSize = 10.5.sp, color = Alidade.Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 280.dp).glass(RoundedCornerShape(7.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** The sighting reticle at the centre of the unobstructed map. */
@Composable
fun Crosshair(modifier: Modifier = Modifier) {
    Canvas(modifier.size(36.dp)) {
        val c = center
        val halo = Color.White.copy(alpha = 0.9f)
        listOf(halo to 4.5f, Alidade.Ink to 2f).forEach { (color, w) ->
            drawCircle(color, radius = 12 * density, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(w * density * 0.75f))
            drawLine(color, Offset(c.x, c.y - 6 * density), Offset(c.x, c.y + 6 * density), w * density)
            drawLine(color, Offset(c.x - 6 * density, c.y), Offset(c.x + 6 * density, c.y), w * density)
        }
    }
}
