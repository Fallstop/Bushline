package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** Floating surface for anything drawn straight on the map. */
fun Modifier.floating(shape: Shape = CircleShape) =
    this.shadow(6.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.22f), spotColor = Alidade.Ink.copy(alpha = 0.22f))
        .background(Alidade.Button, shape)

/** A square button matching the bezel, so instruments read as one row of separate pieces. */
@Composable
fun Island(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
           tint: Color = Alidade.Ink, active: Boolean = false, activeFill: Color = Alidade.FixTint) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.size(48.dp).shadow(6.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.25f))
            .background(if (active) activeFill else Alidade.Sheet, shape).border(1.dp, Alidade.Ink.copy(alpha = 0.12f), shape)
            .clip(shape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp)) }
}

/** The map's credit, short enough never to be cut off; the whole line opens the full credits and licences. */
@Composable
fun AttributionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "show sources and licences", onClick = onClick)
            .clearAndSetSemantics { contentDescription = "Map data: " + text.removePrefix("© ") },
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text, style = Type.small.copy(fontSize = 11.sp, lineHeight = 13.sp, color = Alidade.Ink2),
            modifier = Modifier.background(Alidade.Button.copy(alpha = 0.8f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
