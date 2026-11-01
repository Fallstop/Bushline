package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type

@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), style = Type.eyebrow, modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
fun Section(title: String) {
    Spacer(Modifier.size(18.dp))
    Eyebrow(title, Modifier.semantics { heading() })
    Spacer(Modifier.size(6.dp))
}

@Composable
fun PanelTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })

/** Header row used by summaries: optional leading control, eyebrow + title, optional trailing control. */
@Composable
fun CardHead(
    eyebrow: String,
    title: String,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) { Box(Modifier.padding(end = 4.dp)) { leading() } }
        Column(Modifier.weight(1f)) { Eyebrow(eyebrow); PanelTitle(title) }
        trailing?.invoke()
    }
}

@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = Alidade.Ink, modifier = Modifier.size(22.dp)) }
}

@Composable
fun ActionButton(label: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape)
            .background(if (primary) Alidade.Ink else Alidade.Paper)
            .then(if (primary) Modifier else Modifier.border(1.5.dp, Alidade.Line, shape))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val tint = if (primary) Alidade.Paper else Alidade.Ink
        if (icon != null) { Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp)); Spacer(Modifier.width(7.dp)) }
        Text(label, style = Type.label.copy(color = tint), maxLines = 1)
    }
}

@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** Tappable summary area: tapping it is the large, obvious way to reveal details. */
@Composable
fun SummaryButton(label: String, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClickLabel = "Show details", onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = Type.small, modifier = Modifier.width(118.dp))
        Text(value, style = Type.body.copy(color = Alidade.Ink), modifier = Modifier.weight(1f))
    }
    HorizontalDivider(color = Alidade.Line2)
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.small, modifier = modifier.padding(top = 12.dp))

@Composable
fun Flag(text: String, warn: Boolean = false) {
    Text(
        text, style = Type.small.copy(color = if (warn) Alidade.MarkerInk else Alidade.Ink2),
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (warn) Alidade.Warn else Alidade.Tint)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

@Composable
fun ListRow(title: String, subtitle: String, trailing: String?, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Text(trailing, style = Type.number, modifier = Modifier.padding(start = 8.dp))
    }
    HorizontalDivider(color = Alidade.Line2)
}
