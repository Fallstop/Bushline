package nz.bushline.app.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

private val TabIcons = mapOf(Tab.Map to Icons.Map, Tab.Packs to Icons.Pack, Tab.Routes to Icons.Route, Tab.Sky to Icons.Sky)

fun grabLabel(d: Detent) = when (d) {
    Detent.Peek -> "Show details"
    Detent.Half -> "Expand panel fully"
    Detent.Full -> "Collapse panel"
}

/**
 * Bottom plate: ruler edge with the grab control, a sheet whose height follows [detent], then the
 * section tabs. Content receives whether details should be shown (anything above Peek).
 */
@Composable
fun Baseplate(
    detent: Detent,
    metersPerPixel: Double?,
    tab: Tab,
    halfHeight: Dp,
    fullHeight: Dp,
    onGrab: () -> Unit,
    onDetent: (Detent) -> Unit,
    onTab: (Tab) -> Unit,
    onPlateHeight: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(expanded: Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
    // The grab target overhangs the plate by GRAB_OVERHANG so it keeps a full 48 dp height while the
    // ruler edge stays 30 dp; the empty strip has no pointer input, so map gestures pass through it.
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(top = GRAB_OVERHANG).fillMaxWidth().testTag("plate").onSizeChanged { onPlateHeight(it.height) }
                .shadow(10.dp, shape, ambientColor = Alidade.Ink.copy(alpha = 0.2f))
                .background(Alidade.Plate, shape).border(1.dp, Alidade.Ink.copy(alpha = 0.10f), shape),
        ) {
            val drag = remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.fillMaxWidth().height(30.dp).draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { drag.floatValue += it },
                    onDragStarted = { drag.floatValue = 0f },
                    onDragStopped = {
                        val d = drag.floatValue
                        if (d < -40f) onDetent(if (detent == Detent.Peek) Detent.Half else Detent.Full)
                        if (d > 40f) onDetent(if (detent == Detent.Full) Detent.Half else Detent.Peek)
                    },
                ),
            ) {
                ScaleRulerEdge(metersPerPixel, Modifier.fillMaxWidth().padding(start = 14.dp, end = 64.dp))
            }
            val sheet = when (detent) {
                Detent.Peek -> Modifier.heightIn(max = 188.dp)
                Detent.Half -> Modifier.height(halfHeight)
                Detent.Full -> Modifier.height(fullHeight)
            }
            val scroll = rememberScrollState()
            LaunchedEffect(tab) { scroll.scrollTo(0) }
            Column(
                sheet.fillMaxWidth().animateContentSize().verticalScroll(scroll).padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                    .testTag("sheet"),
            ) { content(detent != Detent.Peek) }
            SectionTabs(tab, onTab)
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
        GrabButton(detent, onGrab, Modifier.align(Alignment.TopEnd).padding(end = 4.dp))
    }
}

/** How far the grab target rises above the plate edge. */
val GRAB_OVERHANG = 18.dp

@Composable
private fun GrabButton(detent: Detent, onClick: () -> Unit, modifier: Modifier) {
    val turn by animateFloatAsState(if (detent == Detent.Full) 180f else 0f, label = "grab")
    Box(
        modifier.size(56.dp, 48.dp).clickable(role = Role.Button, onClick = onClick).testTag("grab")
            .semantics {
                contentDescription = grabLabel(detent)
                stateDescription = when (detent) { Detent.Peek -> "Summary"; Detent.Half -> "Details"; Detent.Full -> "Full height" }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            Modifier.padding(top = GRAB_OVERHANG + 1.dp).size(44.dp, 28.dp).clip(RoundedCornerShape(10.dp)).background(Alidade.Tint)
                .border(1.dp, Alidade.Line2, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Chevron, null, tint = Alidade.Ink, modifier = Modifier.size(20.dp).rotate(turn)) }
    }
}

@Composable
private fun SectionTabs(selected: Tab, onTab: (Tab) -> Unit) {
    HorizontalDivider(color = Alidade.Line2)
    Row(Modifier.fillMaxWidth().height(52.dp).selectableGroup()) {
        Tab.entries.forEach { t ->
            val on = t == selected
            Column(
                Modifier.weight(1f).height(52.dp).selectable(selected = on, role = Role.Tab, onClick = { onTab(t) }),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.width(30.dp).height(3.dp).background(if (on) Alidade.Marker else Alidade.Plate, RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp)))
                Spacer(Modifier.height(5.dp))
                Icon(TabIcons.getValue(t), null, tint = if (on) Alidade.Ink else Alidade.Ink3, modifier = Modifier.size(20.dp))
                Text(t.label.uppercase(), style = Type.tab.copy(color = if (on) Alidade.Ink else Alidade.Ink3), modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(5.dp))
            }
        }
    }
}
