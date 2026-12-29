package nz.bushline.app.map

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.PointF
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import nz.bushline.app.BuildConfig
import nz.bushline.app.Perf
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Overlays
import nz.bushline.app.theme.Alidade
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.topo.TopoLayer
import nz.bushline.app.topo.TopoDetail
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.UserLayer
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.coroutines.resume

/** Live features drawn above the basemap: all GeoJSON strings built by [AlidadeStyle] and [UserOverlays]. */
data class MapOverlayData(
    val section: String = AlidadeStyle.EMPTY,
    val position: String = AlidadeStyle.EMPTY,
    /** Offline areas and a download's pieces ([AreaFeatures]); [areaFlash] names an area that just finished, once. */
    val areas: String = AlidadeStyle.EMPTY,
    val areaFlash: String? = null,
    val pin: String = AlidadeStyle.EMPTY,
    val plan: String = AlidadeStyle.EMPTY,
    val selectedPoint: Int? = null,
    val shown: String = AlidadeStyle.EMPTY,
    val recent: String = AlidadeStyle.EMPTY,
    val places: String = AlidadeStyle.EMPTY,
)

/**
 * Hosts a real MapLibre Native [MapView] drawing the verified tile [release] and the [doc] snapshot.
 * The view is created once per composition and its lifecycle follows the hosting LifecycleOwner, so
 * GL resources pause with the activity and are released exactly once when the composable leaves.
 */
@Composable
fun MapHost(
    release: VerifiedRelease?,
    /** False until the persisted release has been read; until then the map draws the style kept from the last launch, if any. */
    releaseKnown: Boolean,
    doc: DocSnapshot?,
    basemap: Basemap,
    overlays: Overlays,
    selectedTrackAssetId: String?,
    insets: MapInsets,
    commands: Flow<MapCommand>,
    /** Every camera change; the flag is true once the camera has come to rest. */
    onCamera: (CameraReadout, Boolean) -> Unit,
    onTap: (Tapped) -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (LatLon) -> Unit = {},
    live: MapOverlayData = MapOverlayData(),
    userLayers: List<UserLayer> = emptyList(),
    imageAdjustment: nz.bushline.app.shell.ImageAdjustment? = null,
    initialCamera: CameraReadout? = null,
    /** Every tap places a point (planning): taps are taken on touch-up, and double-tap zoom is off. */
    pointTaps: Boolean = false,
    onGesture: () -> Unit = {},
    centreAction: String? = "Drop pin at map centre",
    onDetail: (TopoDetail) -> Unit = {},
) {
    val context = LocalContext.current
    val graph = (context.applicationContext as nz.bushline.app.BushlineApplication).graph
    val tiles = graph.tiles
    val origin = tiles.renderOrigin
    val reloads by tiles.reloads.collectAsState()
    val shownBasemap by rememberUpdatedState(basemap)
    val shownOverlays by rememberUpdatedState(overlays)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current.density
    val mapView = remember { MapView(context, mapOptions()).apply {
        onCreate(null)
        // The Compose node below exposes the visible map and its actions once.
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    } }
    val settled = remember { mutableStateOf(initialCamera) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val cameraCallback by rememberUpdatedState(onCamera)
    val tapCallback by rememberUpdatedState(onTap)
    val longPressCallback by rememberUpdatedState(onLongPress)
    val quickTaps = remember { QuickTaps(context) }
    val topo = remember { TopoLayer(context, graph.topo, graph.cacheRoot) }
    val topoPacks by graph.topo.packs.collectAsState()
    val scope = rememberCoroutineScope()
    val docSources = remember { DocSources(scope) }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> {
                    MapSnapshots.trim()
                    mapView.onStop()
                }
                else -> Unit
            }
        }
        val memory = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                MapSnapshots.trim()
                mapView.onLowMemory()
            }
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) MapSnapshots.trim()
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) mapView.onLowMemory()
            }
        }
        lifecycle.addObserver(observer)
        context.registerComponentCallbacks(memory)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterComponentCallbacks(memory)
            // Unwind whatever state the observer had driven the view to before destroying it.
            val current = lifecycle.currentState
            if (current.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (current.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            MapBridge.fromScreen = null
            MapBridge.project = null
            MapBridge.style.value = null
            MapBridge.restyling.value = false
            docSources.clear()
            MapSnapshots.trim()
            mapView.onDestroy()
            topo.close()
        }
    }

    // Whether the basemap now hides the vector detail beneath it, which is then not drawn at all.
    var rasterFrom by remember { mutableStateOf(emptyMap<Basemap, Double>()) }
    var underRaster by remember { mutableStateOf(false) }
    var osmDetail by remember { mutableStateOf(TopoDetail.Normal) }
    // Topo covers from wherever its packs draw on this screen; with no packs it covers nothing.
    fun coveredFrom(b: Basemap) = if (b == Basemap.Topo) topo.drawsFrom else rasterFrom[b]
    // The projection's target sits between the instruments and the sheet. On launch MapLibre
    // initially has no padding, so it needs the physical screen centre to restore the same pixels.
    fun reportIdle(m: MapLibreMap) {
        val readout = MapCamera.readout(m, mapView.pixelRatio)
        val centre = if (mapView.width > 0 && mapView.height > 0) {
            val p = m.projection.fromScreenLocation(MapCamera.middle(mapView))
            LatLon(p.latitude, p.wrap().longitude)
        } else readout.target
        graph.topo.centre(readout.target)
        settled.value = readout
        cameraCallback(readout.copy(screenCentre = centre), true)
        MapBridge.projectionChanged?.invoke()
    }
    val gesture by rememberUpdatedState(onGesture)
    val focus = remember(density, mapView) { MapFocus(density, mapView, { shownBasemap }) { gesture() } }
    // Listeners and the starting camera are set once; only the style follows the release.
    var ready by remember { mutableStateOf<MapLibreMap?>(null) }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(mapView) {
        val m = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        Perf.mark("map.ready")
        MapCamera.configure(m, initialCamera, focus)
        val ratio = mapView.pixelRatio
        m.addOnCameraMoveListener {
            MapBridge.projectionChanged?.invoke()
            cameraCallback(MapCamera.readout(m, ratio, includeBounds = false), false)
            underRaster = AlidadeStyle.underRaster(coveredFrom(shownBasemap), m.cameraPosition.zoom, underRaster)
        }
        m.addOnCameraIdleListener { reportIdle(m) }
        val tap = { point: LatLng ->
            val hit = Perf.span("tap.hitTest") { MapCamera.hitTest(m, point, quickTaps.enabled) }
            Perf.span("tap.handle") { tapCallback(Tapped(hit, LatLon(point.latitude, point.wrap().longitude))) }
        }
        m.addOnMapClickListener { point -> if (!quickTaps.enabled && !quickTaps.handledJustNow()) tap(point); true }
        quickTaps.onPoint = { p -> tap(m.projection.fromScreenLocation(p)) }
        quickTaps.observe(mapView)
        m.addOnMapLongClickListener { p -> longPressCallback(LatLon(p.latitude, p.wrap().longitude)); true }
        mapView.addOnDidFinishRenderingMapListener { fully -> if (fully) revealed = true }
        mapView.addOnDidBecomeIdleListener {
            osmDetail = if (shownBasemap == Basemap.Vector && tiles.hasMissed) MapCamera.osmDetail(m, mapView) else TopoDetail.Normal
        }
        if (Perf.logging) mapView.addOnDidFinishRenderingMapListener { fully -> if (fully) Perf.mark("map.fullyRendered") }
        if (nz.bushline.app.BuildConfig.DEBUG) FrameStats.attach(mapView)
        MapBridge.fromScreen = { p -> m.projection.fromScreenLocation(p).let { LatLon(it.latitude, it.wrap().longitude) } }
        MapBridge.project = m.projection::toScreenLocations
        MapBridge.projectionChanged?.invoke()
        topo.bind(m)
        ready = m
    }
    val visibleDoc by rememberUpdatedState(doc)
    // A refresh that verifies the same release must not reload the style and blank the map.
    val styleKey = release?.release?.let { it.id to it.layers.map { l -> l.json.blob.sha256 } }
    val styles = remember { StyleLoader(context, origin, graph.privateRoot).also { it.prefetch(scope, basemap, overlays, initialCamera?.zoom ?: 0.0) } }
    // reloads: the network is back after offline misses, which MapLibre would otherwise leave empty.
    LaunchedEffect(ready, styleKey, releaseKnown, reloads) {
        val m = ready ?: return@LaunchedEffect
        // The cached style can draw while the current release is still being wired.
        // That first frame does not mean it is safe for another owner to take over.
        MapBridge.restyling.value = true
        suspend fun show(wanted: StyleLoader.Prepared) {
            val loaded = styles.load(m, wanted) { set ->
                Perf.mark("style.set")
                MapBridge.style.value = set
                // The old Style throws once a new one starts loading, so nothing may touch it meanwhile.
                docSources.clear()
                style = null
            }
            // setStyle clears the previous Style synchronously. A completed deferred can
            // still hold it when another owner has since taken the map.
            if (m.style !== loaded) return
            if (style !== loaded) {
                UserOverlays.install(loaded)
                AreaOverlay.install(loaded)
                DocSymbols.install(loaded, density)
                Perf.mark("style.loaded")
                style = loaded
            }
            rasterFrom = wanted.rasterFrom
            if (BuildConfig.NATIVE_AVIF) docSources.apply(loaded, visibleDoc)
            map = m
        }
        // A launch starts on the style the last one kept, whether or not the release has been read yet.
        if (!styles.started) styles.kept()?.let { show(it) }
        if (!releaseKnown) return@LaunchedEffect
        focus.setCoverage(m, release)
        // The credits read coverage at the first camera report; the style itself does not wait for it.
        val coverage = async(Dispatchers.Default) { Perf.span("release.coverage") { ReleaseSources.prepare(release) } }
        show(styles.wired(release, reloads, shownBasemap, shownOverlays, m.cameraPosition.zoom))
        coverage.await()
        MapBridge.restyling.value = false
        reportIdle(m)
    }
    // If tiles never finish (offline, outside every map), the cover still lifts.
    LaunchedEffect(map) { if (map != null) { delay(1500); revealed = true } }

    LaunchedEffect(map, basemap) { map?.setMaxZoomPreference(AlidadeStyle.maxZoom(basemap)) }

    LaunchedEffect(map, basemap, rasterFrom, topoPacks) {
        topo.setPacks(topoPacks)
        map?.let { underRaster = AlidadeStyle.underRaster(coveredFrom(basemap), it.cameraPosition.zoom, underRaster) }
    }
    // The Topo basemap is its own layer, in the style only while it is the basemap.
    LaunchedEffect(style, basemap, topoPacks) { style.ready()?.let { topo.setPacks(topoPacks); topo.show(it, basemap == Basemap.Topo) } }
    // Tiles that could not be read while offline are asked for again.
    LaunchedEffect(tiles, topo) {
        tiles.reach.collect { topo.network(it) }
    }
    LaunchedEffect(topo) { graph.topo.retries.collect { topo.retry() } }
    val detail = when (basemap) { Basemap.Topo -> topo.detail; Basemap.Vector -> osmDetail; Basemap.Aerial -> TopoDetail.Normal }
    LaunchedEffect(detail) { onDetail(detail) }
    val gaps = basemap == Basemap.Topo && (detail == TopoDetail.Missing || detail == TopoDetail.Partial)
    LaunchedEffect(style, basemap, overlays, underRaster, gaps) {
        val s = style.ready() ?: return@LaunchedEffect
        // Gaps can show locally stored OSM detail. Where both are missing use neutral paper
        // so that the sheet's sea background cannot be mistaken for the coast.
        s.getLayer("topo-background")?.setProperties(PropertyFactory.backgroundColor(if (gaps) "#e8e5de" else "#cee8f4"))
        for (layer in s.layers) {
            // Overlays and user layers manage their own visibility (UserOverlays.syncLayers).
            if (layer.id.startsWith("bl-") || layer.id in AlidadeStyle.SELECTED_TRACK_LAYERS) continue
            val visible = AlidadeStyle.isVisible(layer.id, basemap, overlays, underRaster && !gaps)
            layer.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
        }
    }

    LaunchedEffect(style, doc?.revision) {
        val s = style.ready() ?: return@LaunchedEffect
        if (BuildConfig.NATIVE_AVIF) docSources.apply(s, doc)
        else {
            // The optional upstream comparison build predates the native
            // provider fix. Keep its old GeoJSON source path.
            val files = if (doc == null) emptyMap() else withContext(Dispatchers.IO) {
                runCatching { DocMapFiles.prepare(doc, java.io.File(context.cacheDir, "doc-map")) }
                    .onFailure { android.util.Log.w("MapHost", "DOC map files not written", it) }.getOrNull().orEmpty()
            }
            if (s.isFullyLoaded) for (id in listOf(DocMapFiles.TRACKS, DocMapFiles.HUTS, DocMapFiles.CAMPSITES)) {
                val source = s.getSourceAs<GeoJsonSource>(id) ?: continue
                files[id]?.let { source.setUri(AlidadeStyle.fileUrl(it)) } ?: source.setGeoJson(AlidadeStyle.EMPTY)
            }
        }
    }
    LaunchedEffect(style, live.section) { style.ready()?.getSourceAs<GeoJsonSource>("section")?.setGeoJson(live.section) }
    LaunchedEffect(style, live.position) { style.ready()?.getSourceAs<GeoJsonSource>("position")?.setGeoJson(live.position) }
    LaunchedEffect(style, live.areas) { style.ready()?.let { s -> Perf.span("areas.overlay") { AreaOverlay.set(s, live.areas) } } }
    LaunchedEffect(style, live.areaFlash) { val id = live.areaFlash?.substringBefore('@') ?: return@LaunchedEffect; style.ready()?.let { AreaOverlay.flash(it, id) } }
    LaunchedEffect(style, live.pin) { style.ready()?.let { UserOverlays.set(it, UserOverlays.PIN, live.pin) } }
    LaunchedEffect(style, live.plan) { style.ready()?.let { Perf.span("plan.overlay") { UserOverlays.set(it, UserOverlays.PLAN, live.plan) }; Perf.sinceTap("plan.overlay") } }
    LaunchedEffect(style, live.selectedPoint) { style.ready()?.let { UserOverlays.selectPoint(it, live.selectedPoint) } }
    LaunchedEffect(ready, pointTaps) {
        quickTaps.enabled = pointTaps
        // Two quick taps are two points while planning, never a zoom.
        ready?.uiSettings?.isDoubleTapGesturesEnabled = !pointTaps
    }
    LaunchedEffect(style, live.shown) { style.ready()?.let { UserOverlays.set(it, UserOverlays.SHOWN, live.shown) } }
    LaunchedEffect(style, live.recent) { style.ready()?.let { UserOverlays.setRecent(it, live.recent) } }
    LaunchedEffect(style, live.places) { style.ready()?.let { UserOverlays.set(it, UserOverlays.PLACES, live.places) } }
    LaunchedEffect(style, userLayers, imageAdjustment) {
        val s = style.ready() ?: return@LaunchedEffect
        // Show even a hidden image while adjusting, and restore the saved
        // visibility and opacity on exit. Only the source coordinates move.
        val preview = if (imageAdjustment == null) userLayers else userLayers.map { layer ->
            if (layer.id == imageAdjustment.layer.id) layer.copy(visible = true, opacity = 0.58f) else layer
        }
        val missing = UserOverlays.missingImages(s, preview)
        val images = if (missing.isEmpty()) emptyMap() else withContext(Dispatchers.IO) { UserOverlays.decodeImages(missing, LayerFiles.dir(context)) }
        if (!s.isFullyLoaded) return@LaunchedEffect
        UserOverlays.syncLayers(s, preview, images)
        if (imageAdjustment != null) {
            val source = UserOverlays.image(s, imageAdjustment.layer.id)
            imageAdjustment.missing = source == null
            if (source != null) androidx.compose.runtime.snapshotFlow { imageAdjustment.points }.collect { corners ->
                if (s.isFullyLoaded) source.setCoordinates(UserOverlays.quad(corners))
            }
        }
    }
    LaunchedEffect(style) { style.ready()?.let { s -> ProfileMarker.install(s); ProfileMarker.cursor.collect { ProfileMarker.show(s, it?.at) } } }

    LaunchedEffect(style, selectedTrackAssetId) {
        val s = style.ready() ?: return@LaunchedEffect
        val filter = Expression.eq(Expression.get("assetId"), Expression.literal(selectedTrackAssetId.orEmpty()))
        // A visible layer with an empty filter still asks the source for every tile. With DOC
        // tracks hidden, only a real selection needs the line index.
        val visibility = if (selectedTrackAssetId == null) Property.NONE else Property.VISIBLE
        for (id in AlidadeStyle.SELECTED_TRACK_LAYERS) s.getLayerAs<LineLayer>(id)?.let {
            it.setFilter(filter)
            it.setProperties(PropertyFactory.visibility(visibility))
        }
    }

    // Padding changes keep the map visually still: the target moves to the new visible centre instead,
    // unless a result was just selected, which is fitted again to the new visible area. That is a move, not an
    // animation, so the heading-up follower can't cancel it.
    LaunchedEffect(map, insets) {
        val m = map ?: return@LaunchedEffect
        val pad = doubleArrayOf(insets.left.toDouble(), insets.top.toDouble(), insets.right.toDouble(), insets.bottom.toDouble())
        focus.fit(m, pad)?.let { m.moveCamera(CameraUpdateFactory.newCameraPosition(it)); return@LaunchedEffect }
        val target = if (mapView.width > 0 && mapView.height > 0) m.projection.fromScreenLocation(MapCamera.middle(mapView, insets))
            else m.cameraPosition.target
        m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(m.cameraPosition).target(target)
            .padding(insets.left.toDouble(), insets.top.toDouble(), insets.right.toDouble(), insets.bottom.toDouble()).build()))
    }

    CameraDriver(map, commands, focus)

    val cover by animateFloatAsState(if (revealed) 0f else 1f, tween(450), label = "reveal")
    Box(modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.matchParentSize(),
        )
        Box(Modifier.matchParentSize().semantics {
            traversalIndex = 1f
            contentDescription = if (release != null) "Map" else "Map, overview only"
            val m = map ?: return@semantics
            settled.value?.let { c ->
                stateDescription = "Centre ${nz.bushline.shared.format.Units.latLon(c.target.lat, c.target.lon)}. Zoom ${c.zoom.toInt()}."
            }
            if (centreAction != null) onClick(centreAction) {
                val p = m.cameraPosition.target?.wrap() ?: return@onClick false
                val point = LatLon(p.latitude, p.longitude)
                if (pointTaps) tapCallback(Tapped(MapTap.Nothing, point)) else longPressCallback(point)
                true
            }
            customActions = mapActions(m, mapView, focus, insets)
        })
        // A SurfaceView ignores alpha, so the map is revealed by fading a mist cover away instead.
        if (cover > 0f) Box(Modifier.matchParentSize().graphicsLayer { alpha = cover }.background(Alidade.Mist))
    }
}

private fun Style?.ready() = this?.takeIf { it.isFullyLoaded }

/** Accessible movements work in the same unobstructed rectangle as map fitting. */
private fun mapActions(m: MapLibreMap, view: MapView, focus: MapFocus, pad: MapInsets): List<CustomAccessibilityAction> {
    fun action(name: String, delta: Double = 0.0, dx: Float = 0f, dy: Float = 0f) = CustomAccessibilityAction(name) {
        val w = view.width - pad.left - pad.right
        val h = view.height - pad.top - pad.bottom
        if (w < 1 || h < 1) return@CustomAccessibilityAction false
        focus.userMoved()
        val update = if (delta != 0.0) CameraUpdateFactory.zoomBy(delta) else {
            val middle = MapCamera.middle(view, pad)
            CameraUpdateFactory.newLatLng(m.projection.fromScreenLocation(PointF(middle.x + w * dx, middle.y + h * dy)))
        }
        m.moveCamera(update)
        true
    }
    return listOf(
        action("Zoom in", 1.0), action("Zoom out", -1.0),
        action("Move centre left", dx = -.25f), action("Move centre right", dx = .25f),
        action("Move centre up", dy = -.25f), action("Move centre down", dy = .25f),
    )
}

/**
 * Explicit options: MapView(context) builds them with createFromAttributes, which StrictMode caught
 * reading the disk on the main thread (resources, drawables and filesDir). Bushline draws its own
 * compass, scale and credits, and has no use for MapLibre's defaults there.
 */
private fun mapOptions() = org.maplibre.android.maps.MapLibreMapOptions()
    .compassEnabled(false).logoEnabled(false).attributionEnabled(false).tiltGesturesEnabled(false)
