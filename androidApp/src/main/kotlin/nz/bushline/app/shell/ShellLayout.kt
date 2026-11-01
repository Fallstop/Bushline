package nz.bushline.app.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapInsets
import nz.bushline.app.pack.PackState
import nz.bushline.app.panels.CreditsPanel
import nz.bushline.app.panels.ExplorePanel
import nz.bushline.app.panels.FollowPanel
import nz.bushline.app.panels.PacksPanel
import nz.bushline.app.panels.RoutesPanel
import nz.bushline.app.panels.SkyPanel
import nz.bushline.app.theme.Alidade

/** The map with its chrome drawn over it. [map] is a slot so tests can stand in a plain box. */
@Composable
fun BushlineLayout(state: ShellState, pack: PackState, actions: ShellActions, live: LiveUi = LiveUi(), map: @Composable (MapInsets) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Alidade.Mist)) {
        val density = LocalDensity.current
        var plateHeight by remember { mutableIntStateOf(0) }
        val topPx = WindowInsets.statusBars.getTop(density) + with(density) { 64.dp.roundToPx() }
        val navPx = WindowInsets.navigationBars.getBottom(density)
        // Wide, short windows (landscape) put the plate in a left column so the map keeps its height.
        val side = maxWidth > maxHeight && maxWidth >= 600.dp
        val plateWidth = if (side) SIDE_PLATE_WIDTH else maxWidth
        val plateWidthPx = with(density) { plateWidth.roundToPx() }
        val insets = if (side) MapInsets(left = plateWidthPx, top = topPx) else MapInsets(top = topPx, bottom = plateHeight)
        val ready = (pack as? PackState.Ready)?.pack
        val following = live.recording != null && state.tab == Tab.Map && state.selectedHutId == null

        map(insets)

        // Centred on your own position, the reticle would hide the position dot it is aiming at.
        val onSelf = live.location.fix?.let { state.locate && ShellViewModel.isCentred(state, it.point) } == true
        if (ready != null && state.tab == Tab.Map && state.selectedHutId == null && !state.creditsOpen && !following && !onSelf) {
            val r = with(density) { 18.dp.roundToPx() }
            val cy = topPx + (constraints.maxHeight - topPx - insets.bottom) / 2
            val cx = (insets.left + constraints.maxWidth) / 2
            Crosshair(Modifier.offset { IntOffset(cx - r, cy - r) }.testTag("crosshair"))
        }

        // Later siblings draw and take touches above earlier ones: controls, plate, bezel, then layers.
        val plateDp = if (side) 0.dp else with(density) { plateHeight.toDp() }
        val top = with(density) { topPx.toDp() }
        val nav = with(density) { navPx.toDp() }
        if (state.detent != Detent.Full) {
            // Short windows leave no band for the column; pinch zoom still works.
            if (maxHeight - top - plateDp - GRAB_OVERHANG - 6.dp >= CONTROLS_HEIGHT) {
                MapControls(
                    onZoomIn = { actions.command(MapCommand.ZoomBy(1.0)) },
                    onZoomOut = { actions.command(MapCommand.ZoomBy(-1.0)) },
                    onLocate = actions.live.locate,
                    locateLabel = locateLabel(state, live),
                    locating = state.locate,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = if (side) nav + 8.dp else plateDp + GRAB_OVERHANG + 6.dp),
                )
            }
            AttributionChip(
                when (state.basemap) {
                    Basemap.Topo -> "Topo50 LINZ CC BY 4.0 · © OpenStreetMap · DOC"
                    Basemap.Vector -> "© OpenStreetMap contributors · Protomaps · DOC"
                    Basemap.Aerial -> "Aerial © TDC, Aerial Surveys, LINZ CC BY 4.0 · © OSM · DOC"
                },
                onClick = { actions.update { it.openCredits() } },
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = if (side) plateWidth + 8.dp else 8.dp, bottom = if (side) nav + 2.dp else plateDp + 2.dp),
            )
        }

        Baseplate(
            detent = state.detent,
            metersPerPixel = state.camera?.metersPerPixel,
            tab = state.tab,
            halfHeight = maxHeight * 0.42f,
            fullHeight = maxHeight - top - 30.dp - 53.dp - nav,
            onGrab = { actions.update { it.cycleDetent() } },
            onDetent = { d -> actions.update { it.copy(detent = d) } },
            onTab = { t -> actions.update { it.selectTab(t) } },
            onPlateHeight = { plateHeight = it },
            modifier = Modifier.align(Alignment.BottomStart).width(plateWidth),
        ) { expanded ->
            when {
                state.creditsOpen -> CreditsPanel(pack, onClose = { actions.update { it.closeCredits() } }, imagery = live.imagery)
                following -> FollowPanel(state, live, ready, expanded, actions)
                state.tab == Tab.Map -> ExplorePanel(state, ready, expanded, actions, live)
                state.tab == Tab.Routes -> RoutesPanel(state, ready, expanded, actions, live)
                state.tab == Tab.Packs -> PacksPanel(state, pack, expanded, actions, live)
                else -> SkyPanel(state, expanded, actions, live)
            }
        }

        TopBezel(
            bearing = state.camera?.bearing ?: 0.0, layersOpen = state.layersOpen,
            onGnss = { actions.update { it.selectTab(Tab.Sky) } },
            onCompass = { actions.command(MapCommand.ResetNorth) },
            onLayers = { actions.update { it.toggleLayers() } },
            modifier = Modifier.statusBarsPadding().padding(8.dp),
            gnssLabel = LiveText.chipLabel(live),
            gnss = LiveText.position(live),
            compass = LiveText.compass(live, state.compass),
            onTape = actions.live.toggleCompass,
        )

        if (state.confirm != null) BackHandler { actions.update { it.copy(confirm = null) } }
        if (state.draft != null && state.confirm == null && !state.layersOpen) BackHandler { actions.update { it.copy(draft = null) } }

        if (state.layersOpen) {
            val close = { actions.update { it.toggleLayers() } }
            BackHandler(onBack = close)
            LayersPanel(
                state.basemap, state.overlays,
                modifier = Modifier.align(Alignment.TopEnd).padding(start = 8.dp, end = 8.dp, top = top)
                    .widthIn(max = 440.dp).heightIn(max = (maxHeight - top - nav - 8.dp).coerceAtLeast(120.dp)),
                onBasemap = { b -> actions.update { it.copy(basemap = b) } },
                onOverlays = { o -> actions.update { it.copy(overlays = o) } },
                onClose = close,
                trackCount = ready?.tracks?.size,
                hutNames = ready?.huts?.map { it.name },
                imagery = live.imagery,
                onShowImagery = { b -> actions.frame(b) },
            )
        }
    }
}

private val CONTROLS_HEIGHT = 146.dp
private val SIDE_PLATE_WIDTH = 400.dp

private fun locateLabel(state: ShellState, live: LiveUi): String {
    val fix = live.location.fix
    return when {
        !state.locate -> "Show my position"
        fix == null -> "Stop looking for my position"
        ShellViewModel.isCentred(state, fix.point) -> "Stop showing my position"
        else -> "Centre on my position"
    }
}
