package nz.bushline.app.panels

import androidx.compose.foundation.systemGestureExclusion

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/**
 * True when the user's font size is large enough (150% and up) that side-by-side text runs out of room;
 * rows then wrap and stack instead of cutting words off.
 */
@Composable
fun largeText(): Boolean = LocalDensity.current.fontScale >= 1.5f

@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.eyebrow, modifier = modifier, maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis)

/** Text fields are 48 dp touch targets themselves, with the text centred inside. */
val CenteredField: @Composable (@Composable () -> Unit) -> Unit = { inner ->
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { inner() }
}

/** A thin rule with a small thumb, matching the ruler rather than Material's chunky default. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, label: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.Slider(
        value = value, onValueChange = onChange, valueRange = range,
        thumb = { Box(Modifier.size(20.dp).background(Alidade.Paper, CircleShape).border(2.dp, Alidade.Ink, CircleShape)) },
        track = { st ->
            androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val f = ((st.value - st.valueRange.start) / (st.valueRange.endInclusive - st.valueRange.start)).coerceIn(0f, 1f)
                val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                drawRoundRect(Alidade.Line, cornerRadius = r)
                drawRoundRect(Alidade.Ink, size = size.copy(width = size.width * f), cornerRadius = r)
            }
        },
        modifier = modifier.systemGestureExclusion().semantics { contentDescription = label },
    )
}

/** A group label inside a page body, ruled off to the right like a heading on a printed map's margin. */
@Composable
fun Section(title: String) {
    Spacer(Modifier.height(22.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.section, modifier = Modifier.semantics { heading() }, maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.padding(start = 10.dp).weight(1f).height(1.dp).background(Alidade.Line2))
    }
    Spacer(Modifier.height(4.dp))
}

/**
 * Detail most people never need (provenance, licences, grid references), one tap away instead of
 * on the page. Closed by default, and remembered while the page stays open.
 */
@Composable
fun Disclosure(title: String, modifier: Modifier = Modifier, gap: androidx.compose.ui.unit.Dp = 14.dp, content: @Composable () -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { androidx.compose.runtime.mutableStateOf(false) }
    Spacer(Modifier.height(gap))
    HorizontalDivider(color = Alidade.Line2)
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.label.copy(color = Alidade.Ink2), modifier = Modifier.weight(1f))
        Icon(Icons.Chevron, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp).rotate(if (open) 0f else 180f))
    }
    if (open) Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) { content() }
}

/**
 * Every page starts with this: an optional back control, a title with one line of facts under it,
 * and a close control that returns to the map.
 */
@Composable
fun PageHeader(
    title: String,
    meta: String? = null,
    onBack: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    closeLabel: String = "Close",
    kicker: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    // The pane title makes TalkBack announce each page as it slides in, as it would a new screen.
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { paneTitle = title }, verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) RoundIcon(Icons.Back, "Back", onBack, Modifier.padding(end = 2.dp), plain = true)
        Column(Modifier.weight(1f).padding(start = if (onBack == null) 2.dp else 0.dp)) {
            kicker?.let { Eyebrow(it) }
            val lines = if (largeText()) 5 else 2
            Text(title, style = Type.title, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            meta?.let { Text(it, style = Type.meta, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp)) }
        }
        action?.invoke()
        if (onClose != null) RoundIcon(Icons.Close, closeLabel, onClose, plain = true)
    }
}

/** Every button in a row shares this size: a 44 dp shape inside a 48 dp touch target. */
val BUTTON = 44.dp

/** The corner of every button: the bearing readout's, not a pill. */
val ButtonShape = RoundedCornerShape(10.dp)

/** A button's face: filled ink for the one main action, otherwise a hairline outline on the sheet. */
private fun Modifier.face(primary: Boolean, plain: Boolean = false): Modifier = when {
    plain -> this
    primary -> background(Alidade.Ink, ButtonShape)
    else -> border(1.dp, Alidade.Ink.copy(alpha = 0.22f), ButtonShape)
}

/** 48 dp touch target with a 44 dp face; [primary] fills it ink for the one main action in a row, [plain] leaves the bare icon. */
@Composable
fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
              tint: Color = Alidade.Ink, primary: Boolean = false, plain: Boolean = false, enabled: Boolean = true) {
    Box(
        modifier.size(48.dp).clip(ButtonShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(BUTTON).face(primary, plain), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (!enabled) tint.copy(alpha = .32f) else if (primary) Alidade.Paper else tint, modifier = Modifier.size(19.dp))
        }
    }
}

/**
 * A labelled action. Each page has at most one [primary] (filled ink): the thing it is for. Other
 * actions are outlined with words; icon-only [RoundIcon]s come last and are kept for actions
 * whose icon is universal (share, copy, show on the map, undo, close).
 */
@Composable
fun ActionButton(label: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true) {
    Box(modifier.heightIn(min = 48.dp).clip(ButtonShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.heightIn(min = BUTTON).face(primary && enabled).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            val tint = if (!enabled) Alidade.Ink.copy(alpha = .42f) else if (primary) Alidade.Paper else Alidade.Ink
            if (icon != null) { Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
            Text(label, style = Type.label.copy(color = tint), textAlign = TextAlign.Center)
        }
    }
}

/** Buttons side by side, wrapping onto a second line when large text leaves no room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    FlowRow(modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically) { content() }

@Composable
fun Fact(label: String, value: String, divider: Boolean = true) {
    // Large text stacks the label over its value, since a fixed label column would wrap word by word.
    // One swipe reads "NZTM, E 1604091 N 5470556".
    if (largeText()) Column(Modifier.fillMaxWidth().padding(vertical = 7.dp).semantics(mergeDescendants = true) {}) {
        Text(label, style = Type.meta)
        Text(value, style = Type.body.copy(color = Alidade.Ink))
    } else Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(vertical = 7.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Text(label, style = Type.meta, modifier = Modifier.width(112.dp))
        Text(value, style = Type.body.copy(color = Alidade.Ink), modifier = Modifier.weight(1f))
    }
    if (divider) HorizontalDivider(color = Alidade.Line2)
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, style = Type.small, modifier = modifier.padding(top = 10.dp))

/** A short status beside a figure, outlined in a hairline rather than set on a grey chip. */
@Composable
fun Flag(text: String, warn: Boolean = false) {
    val ink = if (warn) Alidade.MarkerInk else Alidade.Ink2
    Text(
        text, style = Type.small.copy(color = ink),
        modifier = Modifier.border(1.dp, ink.copy(alpha = 0.35f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** A place or item in a list: a kind mark, a name, one line of facts and a trailing figure. */
@Composable
fun ListRow(
    title: String, subtitle: String?, trailing: String?, onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null, divider: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Spacer(Modifier.width(12.dp)) }
        RowText(title, subtitle, trailing, Modifier.weight(1f))
    }
    if (divider) HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = if (leading != null) 36.dp else 0.dp))
}

/**
 * A row's name, facts and figure. With large text the figure joins the facts line and the name may
 * take two lines, so a distance never squeezes a name down to its first letters.
 */
@Composable
fun RowScope.RowText(title: String, subtitle: String?, trailing: String?, modifier: Modifier = Modifier) {
    val large = largeText()
    Column(modifier) {
        Text(title, style = Type.label, maxLines = if (large) 3 else 1, overflow = TextOverflow.Ellipsis)
        val facts = if (large) listOfNotNull(trailing, subtitle?.ifBlank { null }).joinToString(" · ").ifEmpty { null } else subtitle?.ifBlank { null }
        facts?.let { Text(it, style = Type.small, maxLines = if (large) 3 else 1, overflow = TextOverflow.Ellipsis) }
    }
    if (trailing != null && !large) Text(trailing, style = Type.number.copy(fontSize = 15.sp, color = Alidade.Ink2), modifier = Modifier.padding(start = 8.dp))
}

/** A row that leads to another page, marked by a bare glyph. */
@Composable
fun NavRow(icon: ImageVector, title: String, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mark(icon, Alidade.Ink)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = Type.label)
            detail?.let { Text(it, style = Type.small, maxLines = if (largeText()) 3 else 1, overflow = TextOverflow.Ellipsis) }
        }
        Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
    }
}

/** A shelf of things: a name, how many, and a chevron. [alert] is a line only for something to act on. */
@Composable
fun CountRow(
    title: String, count: Int?, icon: ImageVector, modifier: Modifier = Modifier, ink: Color = Alidade.Ink2,
    detail: String? = null, alert: String? = null, divider: Boolean = true, onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mark(icon, if (alert == null) ink else Alidade.MarkerInk)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.label.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
            (alert ?: detail)?.let {
                Text(it, style = Type.small.copy(color = if (alert != null) Alidade.MarkerInk else Alidade.Ink3))
            }
        }
        count?.let { Text("$it", style = Type.number.copy(fontSize = 18.sp, color = if (it == 0) Alidade.Ink3 else Alidade.Ink2), modifier = Modifier.padding(horizontal = 8.dp)) }
        Icon(Icons.Next, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp))
    }
    if (divider) HorizontalDivider(color = Alidade.Line2)
}

/** What kind of thing a row is, as a bare glyph in the kind's ink: no box behind it. */
@Composable
fun Mark(icon: ImageVector, ink: Color) {
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = ink, modifier = Modifier.size(19.dp))
    }
}

@Composable
fun KindMark(kind: nz.bushline.app.shell.DocKind, alerts: Int = 0) {
    val icon = when (kind) {
        nz.bushline.app.shell.DocKind.Track -> Icons.Route; nz.bushline.app.shell.DocKind.Hut -> Icons.Hut
        nz.bushline.app.shell.DocKind.Walk -> Icons.Walk; else -> Icons.Tent
    }
    val ink = if (kind == nz.bushline.app.shell.DocKind.Track) Alidade.Track else Alidade.Ink
    if (alerts <= 0) return Mark(icon, ink)
    Box {
        Mark(icon, ink)
        Icon(Icons.Alert, if (alerts == 1) "DOC alert" else "$alerts DOC alerts", tint = Alidade.MarkerInk,
            modifier = Modifier.align(Alignment.TopEnd).offset(7.dp, (-6).dp)
                .size(17.dp).background(Alidade.Sheet, CircleShape).padding(1.dp))
    }
}
