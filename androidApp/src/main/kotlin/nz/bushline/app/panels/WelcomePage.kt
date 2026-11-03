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
import nz.bushline.app.offline.AreaDraft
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

/**
 * The first launch, as one page over the map rather than a slideshow: what Bushline is for, an honest
 * legend of what works without signal, and the three things people come to do. Closing it, or starting
 * any of them, ends it for good. With no map yet it says why and waits; the starts appear when it arrives.
 */
@Composable
fun ColumnScope.WelcomePage(actions: ShellActions, live: LiveUi, hasServer: Boolean) {
    val offline = offlineAreas()
    val done = { actions.update { it.home() } }
    PeekArea {
        PageHeader("Maps for your own hikes", null, onClose = done, closeLabel = "Skip introduction", kicker = "Kia ora")
        // Body text, not the header's two-line facts slot, so the aerial qualifier is never cut off.
        Text("Topo50 and DOC tracks and huts for all of Aotearoa New Zealand, with aerial photos for a growing share of it.",
            style = Type.body, modifier = Modifier.padding(top = 2.dp))
    }
    if (live.release == null) MapMissing(hasServer, live, actions)
    Section("Without signal")
    Legend({ areaSwatch() }, "Areas you download", "The layers you pick for a trip, such as Topo50 and aerial photos. They work anywhere.")
    Legend({ docSwatch() }, "DOC tracks, huts and campsites",
        if (live.doc != null) "All of New Zealand, kept on this phone." else "All of New Zealand, kept on this phone once Bushline is online.")
    Legend({ blankSwatch() }, "Everywhere else", "Browsing the map needs signal, so download an area before you go.")
    if (live.release == null) {
        Note("Once the map arrives you can find places, plan routes and download areas from here.")
        return
    }
    Section("Start here")
    NavRow(Icons.Search, "Find a place", "A DOC hut, track or campsite, or pasted coordinates") {
        actions.update { it.home().copy(detent = Detent.Full, focusSearch = true) }
    }
    NavRow(Icons.Route, "Plan a route", "Tap the map to add points; legs follow DOC tracks") {
        actions.update { it.home().startPlan(PlanDraft()) }
    }
    NavRow(Icons.Frame, "Download an area for a trip", "Frame it on the map and see the size first") {
        offline.draft.value = AreaDraft()
        actions.update { it.home().open(Route.Offline).open(Route.NewArea) }
    }
    Note("Bushline asks for your location only when you show your position or record a walk.")
    ActionRow { ActionButton("Explore the map", null, done, primary = true, modifier = Modifier.testTag("welcome-done")) }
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
private fun Legend(swatch: DrawScope.() -> Unit, title: String, detail: String) {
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

/** A DOC track in its map orange, with a hut's solid ink dot on it. */
private fun DrawScope.docSwatch() {
    val d = density
    val p = Path().apply { moveTo(4 * d, 25 * d); cubicTo(11 * d, 24 * d, 12 * d, 10 * d, 19 * d, 13 * d); lineTo(28 * d, 7 * d) }
    drawPath(p, Alidade.Track, style = Stroke(2.4f * d, cap = StrokeCap.Round))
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
