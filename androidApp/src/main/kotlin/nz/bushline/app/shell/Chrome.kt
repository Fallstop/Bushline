package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** Floating surface for anything drawn straight on the map. */
fun Modifier.floating(shape: Shape = CircleShape) =
    this.shadow(6.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.22f), spotColor = Alidade.Ink.copy(alpha = 0.22f))
        .background(Alidade.Button, shape)

@Composable
fun MapButton(
    icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    tint: Color = Alidade.Ink, iconRotation: Float = 0f, active: Boolean = false,
) {
    Box(
        modifier.size(48.dp).floating().clip(CircleShape)
            .then(if (active) Modifier.background(Alidade.FixTint) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp).rotate(iconRotation)) }
}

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

/** Source credit beside the scale; the whole line opens the full credits and licences. */
@Composable
fun AttributionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "show sources and licences", onClick = onClick)
            .clearAndSetSemantics { contentDescription = "Map data: ${spokenCredit(text)}" },
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text, style = Type.small.copy(fontSize = 10.sp, lineHeight = 12.sp, color = Alidade.Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.background(Alidade.Button.copy(alpha = 0.78f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * The credit as spoken: at national zoom elevation alone names some 35 councils, which TalkBack would
 * read in full. Long lists stop after a few names; About Bushline, one double-tap away, has them all.
 */
fun spokenCredit(line: String): String = line.split(" · ").joinToString(", ") { part ->
    val names = part.split(", ")
    if (names.size <= 4) part else names.take(3).joinToString(", ") + " and ${names.size - 3} more"
}
