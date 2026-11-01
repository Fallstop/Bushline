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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.MapHost
import nz.bushline.app.map.MapOverlayData
import nz.bushline.app.map.MapTap
import nz.bushline.app.map.UserOverlays
import nz.bushline.shared.geo.LatLon
import nz.bushline.app.pack.CatalogueState
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.pack.MapPackHandle
import nz.bushline.app.pack.MapPackState
import nz.bushline.app.pack.PackState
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
    val pack by vm.pack.collectAsStateWithLifecycle()
    val mapPack by vm.mapPack.collectAsStateWithLifecycle()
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

    val camera = vm.liveCamera.collectAsStateWithLifecycle()
    val compass = vm.compass.collectAsStateWithLifecycle()
    BushlineLayout(state, pack, actions, live, camera = { camera.value }, compass = { compass.value }) { insets ->
        val handle = (mapPack as? MapPackState.Ready)?.handle
        if (handle == null) PackPlaceholder(pack)
        else LeasedMap(handle) { ready, released ->
            val graph = remember(ready) { PlanMath.graph(ready) }
            val legs = remember(state.plan?.points, state.plan?.follow, graph) { state.plan?.let { PlanMath.legs(it, graph) }.orEmpty() }
            MapHost(
                pack = ready, basemap = state.basemap, overlays = state.overlays,
                selectedTrackAssetId = ready.tracks.firstOrNull { it.id == state.selectedTrackId }?.assetId,
                insets = insets, commands = vm.commands, onCamera = vm::onCamera,
                onTap = { (tap, at) -> vm.update { s -> onMapTap(s, tap, at, ready, graph?.lines.orEmpty()) } },
                onLongPress = { p -> vm.update { if (it.planning || it.route is Route.Align) it else it.open(Route.Pin(p)) } },
                modifier = Modifier.fillMaxSize(),
                live = overlayData(state, live, ready, legs),
                userLayers = live.yours.layers,
                initialCamera = vm.savedCamera,
                imagery = (live.imagery as? ImageryState.Ready)?.pack,
                onDestroyed = released,
            )
        }
    }
}

/**
 * Holds a reference on [handle] for exactly as long as a map view draws it: taken when the view is
 * created, given back by MapHost after the view is destroyed, so a store lease never closes early.
 */
@Composable
private fun LeasedMap(handle: MapPackHandle, content: @Composable (InstalledPack, () -> Unit) -> Unit) {
    key(handle) {
        var held by remember { mutableStateOf(false) }
        DisposableEffect(Unit) {
            held = handle.retain()
            onDispose { }
        }
        if (held) content(handle.pack, handle::release)
    }
}

/** While planning every tap adds a point; otherwise taps open what they hit, or close what was open. */
private fun onMapTap(s: ShellState, tap: MapTap, at: LatLon, pack: InstalledPack, lines: List<nz.bushline.shared.plan.Snappable>): ShellState {
    val plan = s.plan
    if (s.planning && plan != null && s.route == Route.Plan) {
        val hut = (tap as? MapTap.Hut)?.let { h -> pack.huts.firstOrNull { it.assetId == h.assetId }?.position }
        return s.copy(plan = plan.copy(points = plan.points + PlanMath.place(at, plan, lines, hut)), confirm = null)
    }
    if (s.route is Route.Align) return s
    return when (tap) {
        is MapTap.Track -> pack.tracks.firstOrNull { it.assetId == tap.assetId }?.let { s.selectTrack(it.id) } ?: s
        is MapTap.Hut -> pack.huts.firstOrNull { it.assetId == tap.assetId }?.let { s.selectHut(it.id) } ?: s
        is MapTap.Place -> s.open(Route.Place(tap.id))
        MapTap.You -> s.open(Route.Position)
        MapTap.Nothing -> when {
            s.route.isThing || s.route == Route.Layers -> s.back()
            s.detent != Detent.Peek -> s.copy(detent = Detent.Peek)
            else -> s
        }
    }
}

private fun overlayData(state: ShellState, live: LiveUi, pack: InstalledPack, legs: List<nz.bushline.shared.plan.Leg>): MapOverlayData {
    val sectionDef = live.recording?.takeIf { it.problem == null }?.section ?: state.draft?.let { d ->
        pack.tracks.firstOrNull { it.id == d.trackId }?.let { SectionChoice.definition(it, pack.manifest.revision, d) }
    }
    val fix = live.location.fix
    val available = (live.library.catalogue as? CatalogueState.Loaded)?.packs?.takeIf { state.route == Route.Offline }
    return MapOverlayData(
        section = sectionDef?.let { AlidadeStyle.lineGeoJson(SectionChoice.line(it)) } ?: AlidadeStyle.EMPTY,
        position = AlidadeStyle.positionGeoJson(fix, fix != null && live.isFresh(fix)),
        pin = UserOverlays.pointGeoJson(state.pin),
        plan = state.plan?.takeIf { state.planning }?.let { UserOverlays.planGeoJson(legs, it.points) } ?: savedRoute(state, live),
        shown = shownLine(state, live),
        places = UserOverlays.placesGeoJson(live.yours.places.map { it.id to it.at.latLon }),
        available = available?.flatMap { it.coverage.outlineFeatures("topo", it.packId) }?.takeIf { it.isNotEmpty() }
            ?.let { """{"type":"FeatureCollection","features":[${it.joinToString(",")}]}""" } ?: AlidadeStyle.EMPTY,
    )
}

@Composable
private fun PackPlaceholder(pack: PackState) {
    val text = when (pack) {
        PackState.Loading -> ""
        PackState.NotBundled -> "This build has no offline pack. Restore the fixture with scripts/fetch-fixture.sh and rebuild."
        is PackState.Failed -> "The offline pack failed verification and was not loaded.\n${pack.reason}"
        is PackState.Ready -> ""
    }
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Text(text, style = Type.body) }
}

/** A saved route keeps its waypoints and dashed straight legs, drawn the way it was planned. */
private fun savedRoute(state: ShellState, live: LiveUi): String {
    val id = (state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording } as? Route.SavedRoute)?.id ?: return AlidadeStyle.EMPTY
    return live.yours.routes.firstOrNull { it.id == id }?.let { r -> UserOverlays.planGeoJson(r.legs, r.waypoints.map { it.latLon }) } ?: AlidadeStyle.EMPTY
}

/** The saved route or walk the stack is about, drawn while its page (or a tool over it) is open. */
private fun shownLine(state: ShellState, live: LiveUi): String {
    val r = state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording } ?: return AlidadeStyle.EMPTY
    if (state.planning) return AlidadeStyle.EMPTY
    return when (r) {
        is Route.SavedRoute -> null
        is Route.Recording -> live.walks.firstOrNull { it.id == r.id }?.let { w -> UserOverlays.shownGeoJson(w.runs.map { run -> run.map { it.at } }, walk = true) }
        else -> null
    } ?: AlidadeStyle.EMPTY
}
