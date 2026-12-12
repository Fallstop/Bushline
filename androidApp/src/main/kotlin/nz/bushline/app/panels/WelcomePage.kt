package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.StatusText
import nz.bushline.app.shell.statusAction
import nz.bushline.app.shell.Detent
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** Leave the map visible on first launch. The details sit below the initial actions. */
@Composable
fun ColumnScope.WelcomePage(actions: ShellActions, live: LiveUi, hasServer: Boolean) {
    val offline = offlineAreas()
    val done = { actions.update { it.home() } }
    val available = live.release != null
    PeekArea {
        PageHeader("Kia ora, welcome to Bushline", "Topo50 maps, tracks and huts across Aotearoa New Zealand.",
            onClose = done, closeLabel = "Skip introduction")
        if (available) {
            ActionRow {
                ActionButton("Find a place", Icons.Search, primary = true, onClick = {
                    actions.update { it.home().copy(detent = Detent.Full, focusSearch = true) }
                })
                ActionButton("Explore the map", Icons.Map, done, modifier = Modifier.testTag("welcome-done"))
            }
            NavRow(Icons.Download, "Download an area for a trip", "Choose what to keep when you lose signal") {
                offline.draft.value = downloadDraft(Basemap.Topo)
                actions.update { it.home().open(Route.Offline).open(Route.NewArea) }
            }
        } else MapMissing(hasServer, live, actions)
    }
    if (available) {
        NavRow(Icons.Route, "Plan a route", "Tap the map to follow tracks and roads") {
            actions.update { it.home().startPlan(PlanDraft()) }
        }
    }
    Section("Without signal")
    Legend({ areaSwatch() }, "Areas you download", "Keep the layers you choose, including Topo or aerial photos.")
    Legend({ docSwatch() }, "DOC tracks, huts and campsites",
        if (live.doc != null) "The national guide is on this phone." else "Bushline saves the national guide when you connect.")
    Legend({ blankSwatch() }, "Everywhere else", "Download your trip area before leaving coverage.")
}

/** The no-map explanation inline, since the floating card stays hidden while this page is open. */
@Composable
private fun MapMissing(hasServer: Boolean, live: LiveUi, actions: ShellActions) {
    val t = StatusText.noMap(hasServer, live.net)
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).background(Alidade.Tint, RoundedCornerShape(14.dp)).padding(14.dp).testTag("welcome-no-map")) {
        Text(t.title, style = Type.label, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text(t.body, style = Type.body, modifier = Modifier.padding(top = 2.dp))
        t.action?.let { a -> ActionRow { ActionButton(a.label, null, statusAction(a, actions), primary = true) } }
    }
}

private val SWATCH = RoundedCornerShape(8.dp)

@Composable
internal fun Legend(swatch: DrawScope.() -> Unit, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Box(Modifier.size(32.dp).clip(SWATCH).background(Alidade.Paper).border(1.dp, Alidade.Line, SWATCH)) { Canvas(Modifier.size(32.dp), onDraw = swatch) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = Type.label)
            Text(detail, style = Type.small.copy(color = Alidade.Ink2))
        }
    }
}

/** An area outline as the map draws it: bark ink, dashed 3-2. */
private fun DrawScope.areaSwatch() {
    val d = density
    drawRoundRect(Alidade.Ink, topLeft = Offset(6 * d, 6 * d), size = size.copy(size.width - 12 * d, size.height - 12 * d),
        style = Stroke(1.6f * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * d, 2 * d))))
}

/** A DOC track in its map red, with a hut's solid ink dot on it. */
private fun DrawScope.docSwatch() {
    val d = density
    val p = Path().apply { moveTo(4 * d, 25 * d); cubicTo(11 * d, 24 * d, 12 * d, 10 * d, 19 * d, 13 * d); lineTo(28 * d, 7 * d) }
    drawPath(p, Alidade.Track, style = Stroke(1.8f * d, cap = StrokeCap.Round))
    drawCircle(Alidade.Paper, 4.6f * d, Offset(19 * d, 13 * d))
    drawCircle(Alidade.Ink, 3.4f * d, Offset(19 * d, 13 * d))
}

/** Bare paper with a faint grid: the map with nothing downloaded and no signal. */
private fun DrawScope.blankSwatch() {
    val d = density
    drawRect(Alidade.Mist)
    for (i in 1..3) {
        val x = i * 8 * d
        drawLine(Alidade.Line, Offset(x, 0f), Offset(x, size.height), 1 * d)
        drawLine(Alidade.Line, Offset(0f, x), Offset(size.width, x), 1 * d)
    }
}
