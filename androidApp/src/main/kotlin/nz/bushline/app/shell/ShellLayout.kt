package nz.bushline.app.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapInsets
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.map.view
import nz.bushline.app.tracking.LiveCompass
import nz.bushline.app.tracking.TrueNorth
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.SessionState
import kotlin.math.roundToInt

/** The map with its chrome drawn over it. [map] is a slot so tests can stand in a plain box. */
@Composable
fun BushlineLayout(
    state: ShellState, actions: ShellActions, live: LiveUi = LiveUi(),
    // Full-rate instruments, read only by the tape and ruler so the rest doesn't recompose per frame.
    camera: () -> CameraReadout? = { state.camera },
    compass: () -> LiveCompass = { live.compass },
    map: @Composable (MapInsets) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Alidade.Mist)) {
        val density = LocalDensity.current
        val sheet = remember { SheetController() }
        var sheetInset by remember { mutableIntStateOf(0) }
        var lastVisibleInset by remember { mutableIntStateOf(0) }
        val statusPx = WindowInsets.statusBars.getTop(density)
        val navPx = WindowInsets.navigationBars.getBottom(density)
        val topPx = statusPx + with(density) { 64.dp.roundToPx() }
        val quiet = state.route == Route.NewArea || state.route is Route.Align || state.route == Route.Welcome || state.route is Route.LocationAsk
        var noticeHeight by remember { mutableIntStateOf(0) }
        // Network and location notices can wrap as text scales. Fit a result
        // between their actual lower edge and the sheet, even in a short window.
        val maxTop = with(density) { (maxHeight - 80.dp).roundToPx().coerceAtLeast(0) }
        val mapTop = minOf(maxTop, topPx + if (quiet) 0 else noticeHeight)
        // Keep the previous framing when a long page leaves only a sliver
        // of map. Re-fitting a saved area into that gap can zoom out several
        // levels and request tiles well outside the area being inspected.
        val fitHeight = with(density) { (maxHeight * 0.23f).coerceIn(100.dp, 192.dp).roundToPx() }
        // Leave at least half of a short landscape screen for the map.
        val side = maxWidth > maxHeight && maxWidth >= 540.dp
        val sheetWidth = if (side) (maxWidth * 0.42f).coerceIn(300.dp, 400.dp).coerceAtMost(maxWidth / 2) else maxWidth
        val insets = if (side) MapInsets(left = with(density) { sheetWidth.roundToPx() }, top = mapTop) else {
            // Reading a full-page guide or typing a search shouldn't re-fit
            // the trip into the status bar and start fetching a whole region.
            val visible = if (state.route is Route.Align) sheetInset else lastVisibleInset
            MapInsets(top = mapTop, bottom = visible.coerceAtMost(maxTop - mapTop))
        }

        map(insets)
        // A small fade keeps the clock and system indicators legible on dense Topo ink and photographs.
        if (statusPx > 0) {
            val shade = if (state.basemap == Basemap.Aerial) Color.Black else Alidade.Sheet
            val gradient = remember(shade) {
                Brush.verticalGradient(0f to shade.copy(alpha = 0.91f), 0.64f to shade.copy(alpha = 0.76f), 1f to shade.copy(alpha = 0f))
            }
            Box(Modifier.fillMaxWidth().height(with(density) { statusPx.toDp() } + 12.dp).background(gradient))
        }
        (state.route as? Route.Align.New)?.let { a ->
            AlignOverlay(a, with(density) { topPx.toDp() },
                with(density) { (if (side) navPx else sheetInset).toDp() }, if (side) sheetWidth else 0.dp)
        }
        (state.route as? Route.Align.Edit)?.let { ImageHandles(it.fit) }
        if (state.route == Route.NewArea) {
            // Use the measured summary size even when large text makes it
            // taller than the usual half-height stop. Raising the sheet to
            // read the details must not reduce the selected area.
            val summary = if (side) navPx else sheet.anchor(Detent.Peek)?.let { sheet.containerPx - it.roundToInt() } ?: sheetInset
            nz.bushline.app.panels.AreaFrame(with(density) { topPx.toDp() }, with(density) { summary.toDp() }, state.camera,
                follow = state.detent == Detent.Peek, left = if (side) sheetWidth else 0.dp, page = sheet.page)
        }

        val at = live.location.fix?.point ?: state.camera?.target
        val coarse = at?.let { LatLon((it.lat * 10).roundToInt() / 10.0, (it.lon * 10).roundToInt() / 10.0) }
        var topRowBottom by remember { mutableFloatStateOf(0f) }
        // The instrument row drops into place on launch while the sheet rises to meet it.
        val entered = remember { MutableTransitionState(false).apply { targetState = true } }
        val roomForInstruments by remember(side, topPx) {
            derivedStateOf { side || sheet.containerPx == 0 || sheet.top >= topPx }
        }
        if (roomForInstruments) {
            AnimatedVisibility(entered, enter = slideInVertically(tween(420, delayMillis = 80)) { -it * 2 } + fadeIn(tween(300, delayMillis = 80))) {
                val recording = live.recording?.state?.takeIf { it != SessionState.STOPPED }
                Row(Modifier.padding(start = if (side) sheetWidth else 0.dp)
                        .statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp).onPlaced { topRowBottom = it.boundsInParent().bottom },
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompassButton(
                        bearing = { camera()?.bearing ?: 0.0 },
                        headingUp = state.headingUp,
                        recording = recording,
                        onClick = {
                            val rotated = camera()?.bearing?.let { b -> val d = ((b % 360) + 360) % 360; d > 0.5 && d < 359.5 } == true
                            // Heading up turns off back to north; a hand-rotated map returns to north first.
                            when {
                                state.headingUp -> { actions.update { it.toggleHeadingUp() }; actions.command(MapCommand.ResetNorth) }
                                rotated -> actions.command(MapCommand.ResetNorth)
                                else -> actions.update { it.toggleHeadingUp() }
                            }
                        },
                    )
                    Bezel(bearing = { camera()?.bearing ?: 0.0 }, heading = { TrueNorth.of(compass().reading, coarse) }, modifier = Modifier.weight(1f))
                    Island(Icons.Layers, "Map layers", { actions.update { it.toggle(Route.Layers) } }, Modifier.testTag("layers-button"),
                        active = Route.Layers in state.stack, activeFill = Alidade.Line2)
                }
            }
        }

        val gap = with(density) { 8.dp.toPx() }
        val roomForNotice by remember(side, topPx, gap) {
            derivedStateOf { side || sheet.top >= topPx + noticeHeight + gap }
        }
        if (!quiet && roomForNotice) Box(Modifier
            .padding(top = with(density) { topPx.toDp() }, start = if (side) sheetWidth + 8.dp else 8.dp, end = 8.dp)
            .onSizeChanged { noticeHeight = it.height }
        ) { MapStatusSlip(state, live, actions) }

        // Credit and locate ride on the sheet's top edge and fade out as it rises past half.
        var rowPx by remember { mutableIntStateOf(0) }
        val fadeSpan = with(density) { 96.dp.toPx() }
        // In a short window the sheet edge can sit under the top row; then they step aside rather than cover it.
        val room = { sheet.top - rowPx - gap >= topRowBottom }
        val visible by remember(side) { derivedStateOf { side || (controlsAlpha(sheet, fadeSpan) > 0.05f && room()) } }
        if (visible) {
            Row(
                Modifier.fillMaxWidth().padding(start = if (side) sheetWidth + 8.dp else 8.dp, end = 12.dp)
                    .onSizeChanged { rowPx = it.height }
                    .offset {
                        val y = if (side) sheet.containerPx - rowPx - gap - navPx else sheet.top - rowPx - gap
                        IntOffset(0, y.roundToInt())
                    }
                    .graphicsLayer { alpha = if (side) 1f else controlsAlpha(sheet, fadeSpan) },
                verticalAlignment = Alignment.Bottom,
            ) {
                Box(Modifier.weight(1f)) {
                    val credit = remember(live.release, live.topo, state.basemap, state.camera, live.doc, state.overlays.hillshade) {
                        Credit.line(Credit.names(live.release, state.basemap, state.camera?.view(), live.doc != null, state.overlays.hillshade, live.topo))
                    }
                    AttributionChip(credit, onClick = { actions.update { it.open(Route.About) } })
                }
                Island(Icons.Locate, locateLabel(state, live), actions.live.locate, Modifier.testTag("locate"),
                    tint = if (state.locate || state.keepCentred) Alidade.Fix else Alidade.Ink,
                    active = state.keepCentred && live.location.fix?.let(live::isFresh) == true)
            }
        }

        MapSheet(
            controller = sheet,
            stack = state.stack,
            detent = state.detent,
            onDetent = { d -> actions.update { it.copy(detent = d,
                searchCentre = it.searchCentre.takeUnless { _ -> it.route == Route.Home && d != Detent.Full }) } },
            onInset = { height ->
                sheetInset = height
                val limit = if (state.route == Route.NewArea) maxTop else sheet.containerPx - fitHeight
                if (height <= limit - mapTop) lastVisibleInset = height
            },
            topLimitPx = statusPx + with(density) { 8.dp.roundToPx() },
            modifier = Modifier.width(sheetWidth),
            side = side,
            metersPerPixel = { camera()?.metersPerPixel },
            onMeasure = { actions.update { s -> if (s.planning) s else s.startPlan(PlanDraft(measuring = true, follow = false)) } },
        ) { route -> SheetPages(route, state, actions, live) }

        BackHandler(enabled = state.stack.size > 1 || state.detent != Detent.Peek || state.confirm != null || state.query.isNotEmpty()) {
            actions.update { it.backOrConfirm() }
        }
    }
}


/** 1 while the sheet sits at or below half height, fading to 0 over [span] as it rises. */
private fun controlsAlpha(sheet: SheetController, span: Float): Float {
    // Without a Half detent (a tall summary at large text sizes) they fade as soon as the sheet leaves Peek.
    val half = sheet.anchor(Detent.Half) ?: sheet.anchor(Detent.Peek) ?: return 1f
    return ((sheet.top - (half - span)) / span).coerceIn(0f, 1f)
}

internal fun locateLabel(state: ShellState, live: LiveUi): String {
    val recording = live.recording?.state == SessionState.ACTIVE
    return when {
        state.keepCentred && recording -> "Stop keeping the map centred"
        state.keepCentred && live.location.fix == null -> "Stop looking for my position"
        state.keepCentred -> "Stop showing my position"
        state.locate || recording -> "Keep my position centred"
        else -> "Show my position"
    }
}
