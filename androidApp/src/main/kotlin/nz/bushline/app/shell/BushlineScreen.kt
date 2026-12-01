package nz.bushline.app.shell

import android.Manifest
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.MapHost
import nz.bushline.app.map.MapOverlayData
import nz.bushline.app.map.MapTap
import nz.bushline.app.map.UserOverlays
import nz.bushline.shared.geo.LatLon
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.theme.Type
import nz.bushline.shared.geo.BoundingBox

/** Everything the chrome can ask for; the map itself is a separate slot so the chrome is testable alone. */
data class ShellActions(
    val update: ((ShellState) -> ShellState) -> Unit,
    val command: (MapCommand) -> Unit,
    val frame: (BoundingBox) -> Unit,
    val live: LiveActions = LiveActions(),
)

@Composable
fun BushlineScreen(vm: ShellViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val actions = remember(vm) { ShellActions(vm::update, vm::command, { vm.frame(it) }, vm.actions) }
    val activity = LocalActivity.current

    LifecycleStartEffect(vm) {
        vm.setForeground(true)
        onStopOrDispose { vm.setForeground(false) }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onPermissionResult(activity?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.ACCESS_FINE_LOCATION) } ?: true)
    }
    LaunchedEffect(vm) { vm.permissionRequests.collect { launcher.launch(it) } }
    // The map runs under the status bar: aerial photos and the satellite base are dark, the other basemaps pale.
    val view = LocalView.current
    LaunchedEffect(activity, state.basemap) {
        activity?.window?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = state.basemap != Basemap.Aerial }
    }

    val camera = vm.liveCamera.collectAsStateWithLifecycle()
    val compass = vm.compass.collectAsStateWithLifecycle()
    val map by vm.mapRelease.collectAsStateWithLifecycle()
    val outlines = nz.bushline.app.panels.areaOverlay(state.route)
    val importing = nz.bushline.app.panels.importPreview(state.route)
    val scope = rememberCoroutineScope()
    val planTaps = remember(vm) { PlanTaps(scope, vm::update) }
    // Process-wide, so decoded photos outlive a rotation.
    val photos = (androidx.compose.ui.platform.LocalContext.current.applicationContext as nz.bushline.app.BushlineApplication).graph.photos
    androidx.compose.runtime.CompositionLocalProvider(nz.bushline.app.panels.LocalPhotos provides photos) {
        BushlineLayout(state, actions, live, camera = { camera.value }, compass = { compass.value }) { insets ->
            val doc = live.doc
            // Only planning snaps to tracks, so the graph is not built until a plan starts.
            val graph by PlanMath.rememberGraph(doc.takeIf { state.plan != null })
            val legs by PlanLegs.remember(state.plan, graph)
            MapHost(
                release = map.release, releaseKnown = map.known, doc = doc, basemap = state.basemap, overlays = state.overlays,
                selectedTrackAssetId = state.selectedTrackId?.let { doc?.track(it)?.assetId },
                insets = insets, commands = vm.commands, onCamera = vm::onCamera,
                onTap = { (tap, at) ->
                    val near = { p: LatLon, within: Double -> PlanLegs.candidates(graph, p, within) }
                    if (!planTap(vm.state.value, tap, at, doc, planTaps, near)) vm.update { s -> onMapTap(s, tap, at, doc, near) }
                },
                onLongPress = { p -> vm.update { if (it.planning || it.route is Route.Align) it else it.open(Route.Pin(p)) } },
                modifier = Modifier.fillMaxSize(),
                live = overlayData(state, live, doc, legs, outlines).let { d -> importing?.let { d.copy(plan = it) } ?: d },
                userLayers = live.yours.layers,
                initialCamera = vm.savedCamera,
                pointTaps = state.planning && state.plan != null && state.route == Route.Plan,
            )
            if (map.known && map.release == null && state.route != Route.Welcome) NoMapNotice(live.hasServer, live.net, insets, actions)
        }
    }
}

/**
 * A planning tap that has to wait: snapping onto the walking network happens off the main thread, and
 * a tap made while one is waiting goes after it. False leaves the tap to [onMapTap], as without a network.
 */
private fun planTap(s: ShellState, tap: MapTap, at: LatLon, doc: DocSnapshot?, taps: PlanTaps, near: (LatLon, Double) -> List<nz.bushline.shared.plan.Snappable>): Boolean {
    val plan = s.plan?.takeIf { s.planning && s.route == Route.Plan } ?: return false
    val hut = (tap as? MapTap.Hut)?.let { h -> doc?.pointByAsset(h.assetId)?.position }
    val net = PlanLegs.network?.takeIf { plan.follow && it.name.value != null }
    when {
        net != null -> taps.tap(plan.session, hut ?: at) { PlanMath.placeOnNetwork(at, hut, net::snap) }
        !taps.idle -> taps.tap(plan.session, PlanMath.place(at, plan, near, hut), null)
        else -> return false
    }
    return true
}

/** While planning every tap adds a point; otherwise taps open what they hit, or close what was open. */
private fun onMapTap(s: ShellState, tap: MapTap, at: LatLon, doc: DocSnapshot?, near: (LatLon, Double) -> List<nz.bushline.shared.plan.Snappable>): ShellState {
    val plan = s.plan
    if (s.planning && plan != null && s.route == Route.Plan) {
        val hut = (tap as? MapTap.Hut)?.let { h -> doc?.pointByAsset(h.assetId)?.position }
        return s.copy(plan = plan.copy(points = plan.points + PlanMath.place(at, plan, near, hut)), confirm = null)
    }
    if (s.route is Route.Align) return s
    return when (tap) {
        is MapTap.Track -> doc?.trackByAsset(tap.assetId)?.let { s.selectTrack(it.id) } ?: s
        is MapTap.Hut -> doc?.pointByAsset(tap.assetId)?.let { s.selectHut(it.id) } ?: s
        is MapTap.Place -> s.open(Route.Place(tap.id))
        is MapTap.Area -> when (s.route) {
            Route.NewArea, Route.Area(tap.id) -> s
            is Route.Area -> s.back().open(Route.Area(tap.id))
            else -> s.open(Route.Area(tap.id))
        }
        MapTap.You -> s.open(Route.Position)
        MapTap.Nothing -> when {
            s.route.isThing || s.route == Route.Layers -> s.back()
            s.detent != Detent.Peek -> s.copy(detent = Detent.Peek)
            else -> s
        }
    }
}

@Composable
private fun overlayData(state: ShellState, live: LiveUi, doc: DocSnapshot?, legs: List<nz.bushline.shared.plan.Leg>, outlines: nz.bushline.app.panels.AreaMapData): MapOverlayData {
    // Camera settles, sheet changes and search keystrokes must not serialize every saved feature again.
    val sectionDef = remember(live.recording, state.draft, doc) {
        live.recording?.takeIf { it.problem == null }?.section ?: state.draft?.let { d ->
            doc?.track(d.trackId)?.let { SectionChoice.definition(it, doc.revision, d) }
        }
    }
    val section = remember(sectionDef) { sectionDef?.let { AlidadeStyle.lineGeoJson(SectionChoice.line(it)) } ?: AlidadeStyle.EMPTY }
    val fix = live.location.fix
    val fresh = fix != null && live.isFresh(fix)
    val position = remember(fix, fresh) { AlidadeStyle.positionGeoJson(fix, fresh) }
    val pin = remember(state.pin) { UserOverlays.pointGeoJson(state.pin) }
    val saved = state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording }
    val plan = remember(state.plan, state.planning, legs, saved, live.yours.routes) {
        state.plan?.takeIf { state.planning }?.let { UserOverlays.planGeoJson(legs, it.points) } ?: savedRoute(state, live)
    }
    val walking = live.recording?.takeIf { !it.following }?.trail
    val docWalk = docWalkLine(state, live)
    val shown = remember(saved, state.planning, live.walks, walking, docWalk) { docWalk ?: shownLine(state, live) }
    val places = remember(live.yours.places) { UserOverlays.placesGeoJson(live.yours.places.map { it.id to it.at.latLon }) }
    return remember(section, position, pin, plan, shown, places, outlines) {
        MapOverlayData(section = section, position = position, pin = pin, plan = plan, shown = shown, places = places, areas = outlines.json, areaFlash = outlines.flash)
    }
}

/**
 * The line of the DOC walk whose page is open, drawn as a selected DOC track is, or null when there is
 * none to draw: no walk open, or the guide has only the walk's point. Read from storage off the main thread.
 */
@Composable
private fun docWalkLine(state: ShellState, live: LiveUi): String? {
    val id = (state.stack.lastOrNull { it.isThing } as? Route.DocWalk)?.id?.takeIf { !state.planning }
    val guide = live.guide
    val line by androidx.compose.runtime.produceState<String?>(null, id, guide) {
        // The last walk's line must not stay on the map while the next one's is read.
        value = null
        value = if (id == null || guide == null) null
        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { guide.line(id) }.takeIf { it.isNotEmpty() }
            ?.let { UserOverlays.docGeoJson(it) }
    }
    return line?.takeIf { id != null }
}

/** A saved route keeps its waypoints and dashed straight legs, drawn the way it was planned. */
private fun savedRoute(state: ShellState, live: LiveUi): String {
    val id = (state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording } as? Route.SavedRoute)?.id ?: return AlidadeStyle.EMPTY
    return live.yours.routes.firstOrNull { it.id == id }?.let { r -> UserOverlays.planGeoJson(r.legs, r.waypoints.map { it.latLon }) } ?: AlidadeStyle.EMPTY
}

/**
 * The saved route or walk the stack is about, drawn while its page (or a tool over it) is open; otherwise
 * the walk being recorded without a route, which has no other line on the map. Each run is its own line.
 */
private fun shownLine(state: ShellState, live: LiveUi): String {
    if (state.planning) return AlidadeStyle.EMPTY
    val r = state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording }
        ?: return live.recording?.takeIf { !it.following && it.trail.isNotEmpty() }
            ?.let { UserOverlays.shownGeoJson(it.trail, walk = true) } ?: AlidadeStyle.EMPTY
    return when (r) {
        is Route.SavedRoute -> null
        is Route.Recording -> live.walks.firstOrNull { it.id == r.id }?.let { w -> UserOverlays.shownGeoJson(w.runs.map { run -> run.map { it.at } }, walk = true) }
        else -> null
    } ?: AlidadeStyle.EMPTY
}
