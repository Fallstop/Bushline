package nz.bushline.app.map

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.PointF
import android.os.SystemClock
import android.util.Log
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import nz.bushline.app.Perf
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Overlays
import nz.bushline.app.theme.Alidade
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.topo.TopoLayer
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
    val shown: String = AlidadeStyle.EMPTY,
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
    initialCamera: CameraReadout? = null,
    /** Every tap places a point (planning): taps are taken on touch-up, and double-tap zoom is off. */
    pointTaps: Boolean = false,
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
    val mapView = remember { MapView(context, mapOptions()).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val cameraCallback by rememberUpdatedState(onCamera)
    val tapCallback by rememberUpdatedState(onTap)
    val longPressCallback by rememberUpdatedState(onLongPress)
    val quickTaps = remember { QuickTaps(context) }
    val topo = remember { TopoLayer(context, graph.topo) }
    val topoPacks by graph.topo.packs.collectAsState()
    val online by remember { tiles.net.map { it.online } }.collectAsState(true)

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        val memory = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = mapView.onLowMemory()
            override fun onTrimMemory(level: Int) {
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
            MapBridge.style.value = null
            MapBridge.restyling.value = false
            mapView.onDestroy()
            topo.close()
        }
    }

    // Whether the basemap now hides the vector detail beneath it, which is then not drawn at all.
    var rasterFrom by remember { mutableStateOf(emptyMap<Basemap, Double>()) }
    var underRaster by remember { mutableStateOf(false) }
    // Topo covers from wherever its packs draw on this screen; with no packs it covers nothing.
    fun coveredFrom(b: Basemap) = if (b == Basemap.Topo) topo.drawsFrom else rasterFrom[b]
    // Listeners and the starting camera are set once; only the style follows the release.
    var ready by remember { mutableStateOf<MapLibreMap?>(null) }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(mapView) {
        val m = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        Perf.mark("map.ready")
        MapCamera.configure(m, initialCamera)
        val ratio = mapView.pixelRatio
        m.addOnCameraMoveListener {
            cameraCallback(MapCamera.readout(m, ratio, includeBounds = false), false)
            underRaster = AlidadeStyle.underRaster(coveredFrom(shownBasemap), m.cameraPosition.zoom, underRaster)
        }
        m.addOnCameraIdleListener { cameraCallback(MapCamera.readout(m, ratio), true) }
        val tap = { point: LatLng ->
            val hit = Perf.span("tap.hitTest") { MapCamera.hitTest(m, point) }
            Perf.span("tap.handle") { tapCallback(Tapped(hit, LatLon(point.latitude, point.longitude))) }
        }
        m.addOnMapClickListener { point -> if (!quickTaps.enabled && !quickTaps.handledJustNow()) tap(point); true }
        quickTaps.onPoint = { p -> tap(m.projection.fromScreenLocation(p)) }
        mapView.setOnTouchListener(quickTaps)
        m.addOnMapLongClickListener { p -> longPressCallback(LatLon(p.latitude, p.longitude)); true }
        mapView.addOnDidFinishRenderingMapListener { fully -> if (fully) revealed = true }
        if (Perf.logging) mapView.addOnDidFinishRenderingMapListener { fully -> if (fully) Perf.mark("map.fullyRendered") }
        if (nz.bushline.app.BuildConfig.DEBUG) FrameStats.attach(mapView)
        MapBridge.fromScreen = { p -> m.projection.fromScreenLocation(p).let { LatLon(it.latitude, it.longitude) } }
        topo.bind(m)
        ready = m
    }
    // Ready before the style where possible, so the style that loads gets DOC in the same step. Until the
    // snapshot is parsed (seconds in a debug build), the copies written for the stored one last time are drawn.
    val stored by graph.docStored.collectAsState()
    // The copies live in cacheDir, which Android may clear while the app runs; a style finding them gone asks again.
    var docRewrites by remember { mutableIntStateOf(0) }
    // The last generation whose files were all there; a rewrite is asked for only from one, so a failed rewrite cannot loop.
    val verified = remember { intArrayOf(0) }
    val docFiles by produceState<DocCopies?>(null, doc, stored, docRewrites) {
        val root = java.io.File(context.cacheDir, "doc-map")
        val ref = stored
        value = withContext(Dispatchers.IO) {
            when {
                doc != null -> runCatching { Perf.span("doc.mapFiles") { DocMapFiles.prepare(doc, root) } }
                    .onFailure { Log.w("MapHost", "DOC map files not written", it) }.getOrNull().orEmpty()
                ref != null -> DocMapFiles.existing(ref, root)
                else -> emptyMap()
            }
        }?.let { DocCopies(docRewrites, it) }
    }
    val docSources = remember { DocSources() }
    suspend fun applyAndCheckDoc(s: Style) {
        val copies = docFiles ?: return
        if (s.isFullyLoaded) docSources.apply(s, copies)
        // Checked after applying: waiting for IO first held DOC back by about half a second after the style loaded.
        val present = withContext(Dispatchers.IO) { copies.files.values.all { it.isFile } }
        if (present) verified[0] = copies.generation
        else if (copies.generation == docRewrites && docRewrites == verified[0]) docRewrites++
    }
    // A refresh that verifies the same release must not reload the style and blank the map.
    val styleKey = release?.release?.let { it.id to it.layers.map { l -> l.json.blob.sha256 } }
    val scope = rememberCoroutineScope()
    val styles = remember { StyleLoader(context, origin).also { it.prefetch(scope, basemap, overlays, initialCamera?.zoom ?: 0.0) } }
    // reloads: the network is back after offline misses, which MapLibre would otherwise leave empty.
    LaunchedEffect(ready, styleKey, releaseKnown, reloads) {
        val m = ready ?: return@LaunchedEffect
        suspend fun show(wanted: StyleLoader.Prepared): Style {
            val loaded = styles.load(m, wanted) { set ->
                Perf.mark("style.set")
                MapBridge.restyling.value = true
                MapBridge.style.value = set
                // The old Style throws once a new one starts loading, so nothing may touch it meanwhile.
                style = null
            }
            UserOverlays.install(loaded); AreaOverlay.install(loaded); DocSymbols.install(loaded, density)
            if (style !== loaded) Perf.mark("style.loaded")
            style = loaded
            rasterFrom = wanted.rasterFrom
            // Set at once; the effect on (style, docFiles) checks the files are still there.
            docFiles?.let { copies -> docSources.apply(loaded, copies) }
            MapBridge.restyling.value = false
            map = m
            return loaded
        }
        // A launch starts on the style the last one kept, whether or not the release has been read yet.
        if (!styles.started) styles.kept()?.let { show(it) }
        if (!releaseKnown) return@LaunchedEffect
        MapCamera.limit(m, release)
        // The credits read coverage at the first camera report; the style itself does not wait for it.
        val coverage = async(Dispatchers.Default) { Perf.span("release.coverage") { ReleaseSources.prepare(release) } }
        show(styles.wired(release, reloads, shownBasemap, shownOverlays, m.cameraPosition.zoom))
        coverage.await()
        cameraCallback(MapCamera.readout(m, mapView.pixelRatio), true)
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
    LaunchedEffect(online) { if (online) topo.retry() }
    LaunchedEffect(style, basemap, overlays, underRaster) {
        val s = style.ready() ?: return@LaunchedEffect
        for (layer in s.layers) {
            // Overlays and user layers manage their own visibility (UserOverlays.syncLayers).
            if (layer.id.startsWith("bl-")) continue
            val visible = AlidadeStyle.isVisible(layer.id, basemap, overlays, underRaster)
            layer.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
        }
    }

    LaunchedEffect(style, docFiles) { style.ready()?.let { applyAndCheckDoc(it) } }
    LaunchedEffect(style, live.section) { style.ready()?.getSourceAs<GeoJsonSource>("section")?.setGeoJson(live.section) }
    LaunchedEffect(style, live.position) { style.ready()?.getSourceAs<GeoJsonSource>("position")?.setGeoJson(live.position) }
    LaunchedEffect(style, live.areas) { style.ready()?.let { s -> Perf.span("areas.overlay") { AreaOverlay.set(s, live.areas) } } }
    LaunchedEffect(style, live.areaFlash) { val id = live.areaFlash?.substringBefore('@') ?: return@LaunchedEffect; style.ready()?.let { AreaOverlay.flash(it, id) } }
    LaunchedEffect(style, live.pin) { style.ready()?.let { UserOverlays.set(it, UserOverlays.PIN, live.pin) } }
    LaunchedEffect(style, live.plan) { style.ready()?.let { Perf.span("plan.overlay") { UserOverlays.set(it, UserOverlays.PLAN, live.plan) }; Perf.sinceTap("plan.overlay") } }
    LaunchedEffect(ready, pointTaps) {
        quickTaps.enabled = pointTaps
        // Two quick taps are two points while planning, never a zoom.
        ready?.uiSettings?.isDoubleTapGesturesEnabled = !pointTaps
    }
    LaunchedEffect(style, live.shown) { style.ready()?.let { UserOverlays.set(it, UserOverlays.SHOWN, live.shown) } }
    LaunchedEffect(style, live.places) { style.ready()?.let { UserOverlays.set(it, UserOverlays.PLACES, live.places) } }
    LaunchedEffect(style, userLayers) {
        val s = style ?: return@LaunchedEffect
        val missing = UserOverlays.missingImages(s, userLayers)
        val images = if (missing.isEmpty()) emptyMap() else withContext(Dispatchers.IO) { UserOverlays.decodeImages(missing, LayerFiles.dir(context)) }
        if (!s.isFullyLoaded) return@LaunchedEffect
        UserOverlays.syncLayers(s, userLayers, images)
    }
    LaunchedEffect(style) { style.ready()?.let { s -> ProfileMarker.install(s); ProfileMarker.at.collect { ProfileMarker.show(s, it) } } }

    LaunchedEffect(style, selectedTrackAssetId) {
        val s = style.ready() ?: return@LaunchedEffect
        val filter = Expression.eq(Expression.get("assetId"), Expression.literal(selectedTrackAssetId.orEmpty()))
        AlidadeStyle.SELECTED_TRACK_LAYERS.forEach { s.getLayerAs<LineLayer>(it)?.setFilter(filter) }
    }

    val framed = remember(density) { FramedBox(density) }
    // Padding changes keep the map visually still: the target moves to the new visible centre instead,
    // unless a box was just framed, which is fitted again to the new visible area. That is a move, not an
    // animation, so the heading-up follower can't cancel it.
    LaunchedEffect(map, insets) {
        val m = map ?: return@LaunchedEffect
        val pad = doubleArrayOf(insets.left.toDouble(), insets.top.toDouble(), insets.right.toDouble(), insets.bottom.toDouble())
        framed.bounds?.let { box -> framed.fit(m, box, pad)?.let { m.moveCamera(CameraUpdateFactory.newCameraPosition(it)); return@LaunchedEffect } }
        val w = mapView.width.toFloat()
        val h = mapView.height.toFloat()
        val target = if (w > 0 && h > 0) m.projection.fromScreenLocation(
            PointF((insets.left + w - insets.right) / 2, (insets.top + h - insets.bottom) / 2)) else m.cameraPosition.target
        m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(m.cameraPosition).target(target)
            .padding(insets.left.toDouble(), insets.top.toDouble(), insets.right.toDouble(), insets.bottom.toDouble()).build()))
    }

    CameraDriver(map, commands, framed)

    val cover by animateFloatAsState(if (revealed) 0f else 1f, tween(450), label = "reveal")
    Box(modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.matchParentSize().semantics { contentDescription = description(release, doc) },
        )
        // A SurfaceView ignores alpha, so the map is revealed by fading a mist cover away instead.
        if (cover > 0f) Box(Modifier.matchParentSize().graphicsLayer { alpha = cover }.background(Alidade.Mist))
    }
}

/** Slim DOC copies for the map, numbered so a rewrite of the same paths is applied again. */
private data class DocCopies(val generation: Int, val files: Map<String, java.io.File>)

/** Points the style's DOC sources at the slim copies once per style and set of copies: MapLibre re-reads a file on every setUri. */
private class DocSources {
    private var style: Style? = null
    private var copies: DocCopies? = null

    fun apply(s: Style, prepared: DocCopies) {
        if (s === style && prepared == copies) return
        listOf(DocMapFiles.TRACKS, DocMapFiles.HUTS, DocMapFiles.CAMPSITES).forEach { id ->
            val source = s.getSourceAs<GeoJsonSource>(id) ?: return@forEach
            prepared.files[id]?.let { source.setUri(AlidadeStyle.fileUrl(it)) } ?: source.setGeoJson(AlidadeStyle.EMPTY)
        }
        style = s; copies = prepared
        if (prepared.files.isNotEmpty()) Perf.mark("doc.onMap")
    }
}

/** A Style throws once another setStyle starts, such as a device test's probe style; skip it then. */
private fun Style?.ready() = this?.takeIf { it.isFullyLoaded }

private fun description(release: VerifiedRelease?, doc: DocSnapshot?): String =
    if (release != null) "Map" else "Map with no basemap"

/**
 * Explicit options: MapView(context) builds them with createFromAttributes, which StrictMode caught
 * reading the disk on the main thread (resources, drawables and filesDir). Bushline draws its own
 * compass, scale and credits, and has no use for MapLibre's defaults there.
 */
private fun mapOptions() = org.maplibre.android.maps.MapLibreMapOptions()
    .compassEnabled(false).logoEnabled(false).attributionEnabled(false).tiltGesturesEnabled(false)
