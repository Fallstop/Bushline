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
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import nz.bushline.app.map.TrailOverlay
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
    val preview: PlanPreview? = null,
    val placing: Boolean = false,
    val placementIdle: () -> Boolean = { !placing },
    val addPoint: (LatLon, String?, Boolean) -> Unit = { at, name, _ ->
        update { s -> s.copy(plan = s.plan?.put(at, name)) }
    },
)

/** Queue both points as ordinary edits. A second tap after the transition belongs to the new route. */
fun ShellActions.chooseStart(to: Route.PlanTo, from: LatLon, label: String?, hut: Boolean) {
    if (from == to.at) return
    val first = BoundingBox.around(listOf(from, to.at))!!.frame()
    val plan = PlanDraft(initialFit = first)
    update { it.back().startPlan(plan) }
    addPoint(from, label, hut)
    addPoint(to.at, to.label, to.hut)
    command(first)
}

private fun BoundingBox.frame() = MapCommand.Frame(west, south, east, north)

@Composable
fun BushlineScreen(vm: ShellViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val plan = state.plan
    val drawing = if (state.route == Route.NewArea) vm.drawingBoundary.collectAsStateWithLifecycle(false).value else false
    val router = if (plan != null) {
        val revision by vm.network.revision.collectAsStateWithLifecycle()
        val doc = live.doc
        remember(plan.session, doc, revision) { PlanLegs(doc, vm.network.takeIf { it.name.value != null }) }
    } else null
    val preview = if (plan != null && router != null) rememberPreview(plan, router) else null
    val placing by vm.planTaps.pending.collectAsStateWithLifecycle()
    val actions = remember(vm, router, preview, placing) {
        ShellActions(vm::update, vm::command, { vm.frame(it) }, vm.actions, preview, placing > 0, { vm.planTaps.idle }) { at, name, hut ->
            vm.addPoint(router, at, name, hut)
        }
    }
    if (state.route == Route.Plan && plan?.initialFit != null && plan.points.size >= 2 && !actions.placing && preview?.ready == true) {
        LaunchedEffect(plan.session, preview) {
            if (plan.points.size == 2) {
                val bounds = withContext(Dispatchers.Default) {
                    BoundingBox.around(preview.legs.asSequence().flatMap { it.points }.map { it.latLon }.asIterable())
                }
                if (bounds != null) vm.command(MapCommand.Refine(plan.initialFit, bounds.frame()))
            }
            vm.update { s -> if (s.plan?.session == plan.session) s.copy(plan = s.plan.copy(initialFit = null)) else s }
        }
    }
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
    val mapDevice by vm.mapDevice.collectAsStateWithLifecycle()
    // Process-wide, so decoded photos outlive a rotation.
    val photos = (androidx.compose.ui.platform.LocalContext.current.applicationContext as nz.bushline.app.BushlineApplication).graph.photos
    androidx.compose.runtime.CompositionLocalProvider(nz.bushline.app.panels.LocalPhotos provides photos) { nz.bushline.app.photos.PhotoViewerHost {
        BushlineLayout(state, actions, live, camera = { camera.value }, compass = { compass.value }) { insets -> androidx.compose.runtime.key(mapDevice) {
            val doc = live.doc
            val mapData = mapOverlays(state, live, preview?.legs.orEmpty(), preview?.loop)
            MapHost(
                release = map.release, releaseKnown = map.known, doc = doc, basemap = state.basemap, overlays = state.overlays,
                selectedTrackAssetId = state.selectedTrackId?.let { doc?.track(it)?.assetId },
                insets = insets, commands = vm.commands, onCamera = vm::onCamera, onGesture = vm::releaseCamera,
                onDetail = { detail -> vm.update { it.copy(topoDetail = detail) } },
                onTap = { (tap, at) ->
                    val current = vm.state.value
                    val to = current.route as? Route.PlanTo
                    if (current.route == Route.NewArea) vm.boundaryPoint(at)
                    else if (to != null || (current.route == Route.Plan && current.plan != null)) {
                        val hit = (tap as? MapTap.Waypoint)?.index?.takeIf { current.plan != null && it in current.plan.points.indices }
                        val changing = current.plan?.editing?.action
                        if (hit != null && changing != PointEdit.Action.Move && changing != PointEdit.Action.InsertAfter) {
                            if (vm.planTaps.idle) vm.update { s -> s.copy(plan = s.plan?.copy(editing = PointEdit(hit)), confirm = null, detent = Detent.Peek) }
                        } else {
                            val hut = (tap as? MapTap.Hut)?.let { doc?.pointByAsset(it.assetId) }
                            val place = (tap as? MapTap.Place)?.let { h -> live.yours.places.firstOrNull { it.id == h.id } }
                            val fix = live.location.fix?.takeIf { tap == MapTap.You && live.isFresh(it) }
                            val p = hit?.let { current.plan?.points?.get(it) } ?: hut?.position ?: place?.at?.latLon ?: fix?.point ?: at
                            val label = hit?.let { current.plan?.pointNames?.get(it) } ?: hut?.name ?: place?.name ?: fix?.let { "Your position" }
                            if (to != null) actions.chooseStart(to, p, label, hut != null)
                            else if (current.confirm == null) actions.addPoint(p, label, hut != null)
                        }
                    } else vm.update { s -> onMapTap(s, tap, doc) }
                },
                onLongPress = { p ->
                    val to = vm.state.value.route as? Route.PlanTo
                    if (vm.state.value.route == Route.NewArea) vm.boundaryPoint(p)
                    else if (to != null) actions.chooseStart(to, p, null, false)
                    else vm.update { if (it.planning || it.route is Route.Align) it else it.open(Route.Pin(p)) }
                },
                modifier = Modifier.fillMaxSize(),
                live = mapData,
                userLayers = live.yours.layers,
                imageAdjustment = (state.route as? Route.Align.Edit)?.fit,
                initialCamera = vm.savedCamera,
                centreAction = when {
                    drawing -> "Add corner at map centre"
                    state.route is Route.PlanTo -> "Start at map centre"
                    state.route == Route.Plan -> "Place point at map centre"
                    state.route == Route.NewArea || state.route is Route.Align || state.planning -> null
                    else -> "Drop pin at map centre"
                },
                pointTaps = drawing || state.route is Route.PlanTo || (state.planning && state.route == Route.Plan),
            )
        } }
    } }
}

private fun onMapTap(s: ShellState, tap: MapTap, doc: DocSnapshot?): ShellState {
    if (s.route is Route.Align || s.route == Route.NewArea || s.planning) return s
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
        is MapTap.Waypoint -> s
        MapTap.Nothing -> when {
            s.route.isThing || s.route == Route.Layers -> s.back()
            s.detent != Detent.Peek -> s.copy(detent = Detent.Peek)
            else -> s
        }
    }
}

/** Bound dynamic overlay composition to its own group. Loading a DOC line must not
 * replace the MapView that has just received a request to fit the walk. */
@Composable
internal fun mapOverlays(state: ShellState, live: LiveUi, legs: List<nz.bushline.shared.plan.Leg>, loop: MeasuredLoop? = null): MapOverlayData =
    androidx.compose.runtime.key("map-overlays") {
        val outlines = nz.bushline.app.panels.areaOverlay(state.route, loop)
        val importing = nz.bushline.app.panels.importPreview(state.route)
        val overlay = overlayData(state, live, live.doc, legs, outlines)
        importing?.let { overlay.copy(plan = it) } ?: overlay
    }

@Composable
private fun overlayData(state: ShellState, live: LiveUi, doc: DocSnapshot?, legs: List<nz.bushline.shared.plan.Leg>, outlines: nz.bushline.app.panels.AreaMapData): MapOverlayData {
    // Camera settles, sheet changes and search keystrokes must not serialize every saved feature again.
    val foreground = state.stack.lastOrNull { it is Route.SavedRoute || it is Route.Recording || it is Route.Follow || it == Route.Plan }
    val saved = foreground?.takeUnless { it == Route.Plan }
    val active = live.recording?.takeIf { it.problem == null && it.state != nz.bushline.shared.tracking.SessionState.STOPPED }?.section
    val draft = state.draft?.takeIf { foreground is Route.Follow }
    val section = if (active == null && draft == null) AlidadeStyle.EMPTY else {
        // Trimming a long GPX line can move both slider thumbs every frame. Only the
        // latest selection can publish a result. Position updates reuse the geometry.
        val current by produceState(AlidadeStyle.EMPTY, active, draft, doc?.revision) {
            value = withContext(Dispatchers.Default) {
                val def = active ?: draft?.let { d ->
                    if (d.saved != null) d.saved.whole?.let(d::applyTo)
                    else doc?.track(d.trackId)?.let { SectionChoice.definition(it, doc.revision, d) }
                }
                if (def == null) AlidadeStyle.EMPTY else {
                    val drawing = if (active == null) draft?.saved?.drawing else null
                    AlidadeStyle.sectionGeoJson((drawing ?: SectionChoice.Drawing(def)).strokes(def), def)
                }
            }
        }
        current
    }
    val fix = live.location.fix
    val fresh = fix != null && live.isFresh(fix)
    val position = remember(fix, fresh) { AlidadeStyle.positionGeoJson(fix, fresh) }
    // An open place stays recognisable among other markers and when its
    // source layer is hidden. Share the dropped pin's single-point source.
    val hut = remember(state.selectedHutId, doc?.revision) { state.selectedHutId?.let { doc?.point(it)?.position } }
    val place = remember(state.selectedPlaceId, live.yours.places) {
        state.selectedPlaceId?.let { id -> live.yours.places.firstOrNull { it.id == id }?.at?.latLon }
    }
    val focus = if (state.planning) null else state.pin ?: hut ?: place
    val pin = remember(focus) { UserOverlays.pointGeoJson(focus) }
    val planned = state.plan?.takeIf { foreground == Route.Plan && state.route != Route.NewArea }
    val selectedPoint = planned?.editing?.index?.let { i ->
        if (i > 0 && i == planned.points.lastIndex && planned.points[i] == planned.points.first()) 0 else i
    }
    val route = (saved as? Route.SavedRoute)?.let { page -> live.yours.routes.firstOrNull { it.id == page.id }?.let(live::fullRoute) }
    val plan = if (planned != null || route != null) {
        val geometry = remember(planned?.session, route?.id) { UserOverlays.RouteGeometry() }
        val line = if (planned != null) legs else route!!.legs
        val points = planned?.points ?: remember(route) { route!!.waypoints.map { it.latLon } }
        val json by produceState(AlidadeStyle.EMPTY, geometry, line, points) {
            value = withContext(Dispatchers.Default) { geometry.draw(line, points) }
        }
        json
    } else AlidadeStyle.EMPTY
    val docWalk = docWalkLine(state, live)
    val recording = live.recording?.takeIf { saved == null && !state.planning && docWalk == null && it.fixCount >= 2 }
    val trail = if (recording == null) TrailOverlay.EMPTY else androidx.compose.runtime.key(recording.sessionId) {
        val drawing by produceState(TrailOverlay.EMPTY, recording.fixCount) {
            val previous = value
            value = withContext(Dispatchers.Default) { previous.extend(recording.trail, recording.fixCount) }
        }
        drawing
    }
    val shown = if (docWalk != null) docWalk else if (saved is Route.Recording) {
        val lines = live.walks.firstOrNull { it.id == saved.id }?.let(live::fullWalk)?.lines
        if (lines.isNullOrEmpty()) AlidadeStyle.EMPTY else androidx.compose.runtime.key(saved) {
            val line by produceState(AlidadeStyle.EMPTY, lines) {
                value = withContext(Dispatchers.Default) { UserOverlays.shownGeoJson(lines, walk = true) }
            }
            line
        }
    } else trail.earlier
    val places by produceState(AlidadeStyle.EMPTY, live.yours.places) {
        value = if (live.yours.places.isEmpty()) AlidadeStyle.EMPTY else withContext(Dispatchers.Default) {
            UserOverlays.placesGeoJson(live.yours.places.map { it.id to it.at.latLon })
        }
    }
    return remember(section, position, pin, plan, selectedPoint, shown, trail, places, outlines) {
        MapOverlayData(section = section, position = position, pin = pin, plan = plan, selectedPoint = selectedPoint, shown = shown, recent = trail.recent, places = places, areas = outlines.json, areaFlash = outlines.flash)
    }
}

/**
 * The line of the DOC walk whose page is open, drawn as a selected DOC track is, or null when there is
 * none to draw: no walk open, or the guide has only the walk's point. Read from storage off the main thread.
 */
@Composable
private fun docWalkLine(state: ShellState, live: LiveUi): String? {
    val id = state.selectedWalkId?.takeIf { !state.planning }
    val guide = live.guide
    val line by androidx.compose.runtime.produceState<String?>(null, id, guide) {
        // The last walk's line must not stay on the map while the next one's is read.
        value = null
        value = if (id == null || guide == null) null
        else withContext(Dispatchers.IO) { guide.line(id).takeIf { it.isNotEmpty() }?.let { UserOverlays.docGeoJson(it) } }
    }
    return line?.takeIf { id != null }
}
