package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import nz.bushline.app.shell.ListSort
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/**
 * A deletion of [id] that can still be taken back. Nothing is removed until [commit], which runs once
 * the undo has passed or the page closes; [restore] undoes anything shown meanwhile (a layer switched off).
 */
class Pending(val id: String, val label: String, val commit: () -> Unit, val restore: () -> Unit = {})

/** Holds at most one [Pending]: a second deletion finishes the first, as does leaving the page. */
class UndoState {
    var pending by mutableStateOf<Pending?>(null)
        private set
    /** Deleted here for good; kept hidden until the library's own state catches up. */
    var gone by mutableStateOf(setOf<String>())
        private set

    fun offer(p: Pending) { finish(); pending = p }
    fun undo() { pending?.restore(); pending = null }
    fun finish() { pending?.let { gone = gone + it.id; it.commit() }; pending = null }
}

/** Whether a screen reader is exploring by touch; provided by tests, otherwise read from Android. */
val LocalScreenReader = compositionLocalOf<Boolean?> { null }

@Composable
fun rememberUndo(): UndoState {
    val undo = remember { UndoState() }
    // Longer when the user set Android's "Time to take action". With a screen reader the row's focus is lost on delete, so
    // the undo then waits for leaving the page, the app going to the background, or the next deletion instead of a timer.
    val wait = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(UNDO_MILLIS, containsIcons = false, containsText = true, containsControls = true) ?: UNDO_MILLIS
    val context = LocalContext.current
    val reader = LocalScreenReader.current
        ?: remember(context) { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
    DisposableEffect(undo) { onDispose { undo.finish() } }
    // A process killed in the background never disposes the page; finishing here keeps a deletion from coming back.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { undo.finish() }
    LaunchedEffect(undo.pending, reader) { if (undo.pending != null && !reader) { delay(wait); undo.finish() } }
    return undo
}

private const val UNDO_MILLIS = 6_000L

/** Stands in the deleted row's place, so it appears where the user was looking. */
@Composable
fun UndoBar(undo: UndoState) {
    val p = undo.pending ?: return
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp).background(Alidade.Ink, RoundedCornerShape(12.dp))
            .padding(start = 14.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag("undo-bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(p.label, style = Type.body.copy(color = Alidade.Paper), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("Undo", style = Type.label.copy(color = Alidade.Paper),
            modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { undo.undo() }
                .wrapContentHeight().padding(horizontal = 16.dp))
    }
}

data class MenuChoice(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/** The "⋯" on a row: the less common things you can do with it, out of the way of the tap that opens it. */
@Composable
fun MoreMenu(name: String, choices: List<MenuChoice>, plain: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundIcon(Icons.More, "More for $name", { open = true }, plain = plain)
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Alidade.Sheet, shape = RoundedCornerShape(14.dp)) {
            choices.forEach { c ->
                DropdownMenuItem(
                    text = { Text(c.label, style = Type.label) },
                    leadingIcon = { Icon(c.icon, null, tint = Alidade.Ink2, modifier = Modifier.size(18.dp)) },
                    onClick = { open = false; c.onClick() },
                )
            }
        }
    }
}

/** Renames in the row itself; Done or leaving the field keeps a changed, non-blank name. */
@Composable
fun RenameField(name: String, subject: String = name, onDone: (String?) -> Unit) {
    var text by remember(name) { mutableStateOf(name) }
    var focused by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // Done, the tick and the focus loss as the field leaves can all arrive; only the first counts.
    val finish = { if (!finished) { finished = true; onDone(text.trim().takeIf { it.isNotEmpty() && it != name }) } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp).background(Alidade.Paper, RoundedCornerShape(12.dp))
        .border(1.dp, Alidade.Ink.copy(alpha = 0.16f), RoundedCornerShape(12.dp)).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { finish() }),
            decorationBox = CenteredField,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus).semantics { contentDescription = "New name for $subject" }
                // Focus starts false before the request lands; only a real loss of focus ends the edit.
                .onFocusChanged { if (it.isFocused) focused = true else if (focused) finish() })
        RoundIcon(Icons.Check, "Save name", { finish() }, plain = true)
    }
}

/**
 * Recent or Nearby, as two words on the sheet: the chosen one in ink over an ochre rule, like the lubber
 * mark on the compass tape. Each keeps a 48 dp target.
 */
@Composable
fun SortSwitch(sort: ListSort, onSort: (ListSort) -> Unit, modifier: Modifier = Modifier) {
    InlineChoices(ListSort.entries, sort, ListSort::label, modifier, onSort)
}

@Composable
internal fun <T> InlineChoices(options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    Row(modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        options.forEach { s ->
            val on = s == selected
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).selectable(on, role = Role.RadioButton) { onSelect(s) }
                .drawBehind {
                    if (on) {
                        val y = size.height - 9.dp.toPx()
                        drawLine(Alidade.Marker, Offset(10.dp.toPx(), y), Offset(size.width - 10.dp.toPx(), y), 2.dp.toPx())
                    }
                }
                .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(label(s), style = Type.label.copy(color = if (on) Alidade.Ink else Alidade.Ink3))
            }
        }
    }
}
