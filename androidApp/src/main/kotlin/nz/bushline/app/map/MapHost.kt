package nz.bushline.app.map

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlin.math.exp
import kotlin.math.abs
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.ComponentCallbacks2
import android.content.res.Resources
import android.graphics.PointF
import android.graphics.RectF
import android.content.res.Configuration
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import nz.bushline.app.imagery.ImageryPack
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.pack.PackOrigin
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Overlays
import nz.bushline.shared.geo.LatLon
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import nz.bushline.shared.plan.UserLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import kotlin.coroutines.resume

/** Feature hit by a tap on the map, resolved to DOC asset IDs. */
sealed interface MapTap {
    data class Track(val assetId: String) : MapTap
    data class Hut(val assetId: String) : MapTap
    data class Place(val id: String) : MapTap
    data object You : MapTap
    data object Nothing : MapTap
}

/** A tap and where it landed; plan mode uses the location, explore mode the feature. */
data class Tapped(val what: MapTap, val at: LatLon)

/** Insets in physical pixels that the map should keep clear when centring and framing. */
data class MapInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/** Live features drawn above the pack: all GeoJSON strings built by [AlidadeStyle]. */
data class MapOverlayData(
    val section: String = AlidadeStyle.EMPTY,
    val position: String = AlidadeStyle.EMPTY,
    val available: String = AlidadeStyle.EMPTY,
    val pin: String = AlidadeStyle.EMPTY,
    val plan: String = AlidadeStyle.EMPTY,
    val shown: String = AlidadeStyle.EMPTY,
    val places: String = AlidadeStyle.EMPTY,
)

/**
 * Hosts a real MapLibre Native [MapView]. The view is created once per composition and its
 * lifecycle follows the hosting LifecycleOwner, so GL resources pause with the activity and are
 * released exactly once when the composable leaves. [onDestroyed] runs after that release, which
 * is when the pack's files may stop being pinned for this reader.
 */
@Composable
fun MapHost(
    pack: InstalledPack,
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
    imagery: ImageryPack? = null,
    userLayers: List<UserLayer> = emptyList(),
    initialCamera: CameraReadout? = null,
    onDestroyed: () -> Unit = {},
) {
    val context = LocalContext.current
    val tileRuntime = (context.applicationContext as nz.bushline.app.BushlineApplication).graph.tiles
    val tileRelease by tileRuntime.release.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val cameraCallback by rememberUpdatedState(onCamera)
    val tapCallback by rememberUpdatedState(onTap)
    val longPressCallback by rememberUpdatedState(onLongPress)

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
            mapView.onDestroy()
            onDestroyed()
        }
    }

    // Listeners and the starting camera are set once; only the style follows the pack and release.
    var ready by remember { mutableStateOf<MapLibreMap?>(null) }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(mapView) {
        val m = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        configure(m, pack, initialCamera)
        val ratio = mapView.pixelRatio
        m.addOnCameraMoveListener { cameraCallback(readout(m, ratio), false) }
        m.addOnCameraIdleListener { cameraCallback(readout(m, ratio), true) }
        m.addOnMapClickListener { point -> tapCallback(Tapped(hitTest(m, point), LatLon(point.latitude, point.longitude))); true }
        m.addOnMapLongClickListener { p -> longPressCallback(LatLon(p.latitude, p.longitude)); true }
        mapView.addOnDidFinishRenderingMapListener { fully -> if (fully) revealed = true }
        MapBridge.fromScreen = { p -> m.projection.fromScreenLocation(p).let { LatLon(it.latitude, it.longitude) } }
        ready = m
    }
    LaunchedEffect(ready, pack, tileRelease) {
        val m = ready ?: return@LaunchedEffect
        cameraLimit(m, tileRelease)
        val shownBasemap = basemap
        val shownImagery = imagery
        // The style inlines the pack's DOC GeoJSON; building it is too heavy for the main thread.
        val json = withContext(Dispatchers.Default) {
            val localJson = AlidadeStyle.build(
                template = context.assets.open(AlidadeStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() },
                vector = pack.file("vector"), topo = pack.file("topo"),
                tracksGeoJson = pack.file("doc-tracks").readText(), hutsGeoJson = pack.file("doc-huts").readText(),
                coverageGeoJson = coverageMask(pack, shownBasemap, shownImagery),
            )
            tileRelease?.let { nz.bushline.app.tileapi.LayerSources.wireStyle(localJson, it, tileRuntime.renderOrigin) } ?: localJson
        }
        MapBridge.style.value = json
        style = suspendCancellableCoroutine { cont -> m.setStyle(Style.Builder().fromJson(json)) { cont.resume(it) } }
            .also(UserOverlays::install)
        map = m
        cameraCallback(readout(m, mapView.pixelRatio), true)
    }
    // If tiles never finish (offline, outside every map), the cover still lifts.
    LaunchedEffect(map) { if (map != null) { kotlinx.coroutines.delay(1500); revealed = true } }

    // Imagery may finish installing after the style loads, so it is added to the live style.
    LaunchedEffect(imagery) { MapBridge.localImagery = imagery?.let { it.file to it.manifest.styleTileSize } }
    LaunchedEffect(style, imagery) {
        val s = style ?: return@LaunchedEffect
        if (imagery != null && s.getSource(AlidadeStyle.IMAGERY_SOURCE) == null) addImagery(s, imagery, basemap, overlays)
    }

    LaunchedEffect(map, basemap) { map?.setMaxZoomPreference(AlidadeStyle.maxZoom(basemap)) }

    LaunchedEffect(style, basemap, overlays, imagery) {
        val s = style ?: return@LaunchedEffect
        for (layer in s.layers) {
            // Overlays and user layers manage their own visibility (UserOverlays.syncLayers).
            if (layer.id.startsWith("bl-")) continue
            val visible = AlidadeStyle.isVisible(layer.id, basemap, overlays)
            layer.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
        }
    }

    LaunchedEffect(style, basemap, imagery) {
        style?.getSourceAs<GeoJsonSource>("coverage")?.setGeoJson(coverageMask(pack, basemap, imagery))
    }
    LaunchedEffect(style, live.section) { style?.getSourceAs<GeoJsonSource>("section")?.setGeoJson(live.section) }
    LaunchedEffect(style, live.position) { style?.getSourceAs<GeoJsonSource>("position")?.setGeoJson(live.position) }
    LaunchedEffect(style, live.available) { style?.getSourceAs<GeoJsonSource>("available")?.setGeoJson(live.available) }
    LaunchedEffect(style, live.pin) { style?.let { UserOverlays.set(it, UserOverlays.PIN, live.pin) } }
    LaunchedEffect(style, live.plan) { style?.let { UserOverlays.set(it, UserOverlays.PLAN, live.plan) } }
    LaunchedEffect(style, live.shown) { style?.let { UserOverlays.set(it, UserOverlays.SHOWN, live.shown) } }
    LaunchedEffect(style, live.places) { style?.let { UserOverlays.set(it, UserOverlays.PLACES, live.places) } }
    LaunchedEffect(style, userLayers) { style?.let { UserOverlays.syncLayers(it, userLayers, LayerFiles.dir(context)) } }

    LaunchedEffect(style, selectedTrackAssetId) {
        val s = style ?: return@LaunchedEffect
        val filter = Expression.eq(Expression.get("assetId"), Expression.literal(selectedTrackAssetId.orEmpty()))
        AlidadeStyle.SELECTED_TRACK_LAYERS.forEach { s.getLayerAs<LineLayer>(it)?.setFilter(filter) }
    }

    // Padding changes keep the map visually still: the target moves to the new visible centre instead.
    LaunchedEffect(map, insets) {
        val m = map ?: return@LaunchedEffect
        val w = mapView.width.toFloat()
        val h = mapView.height.toFloat()
        val target = if (w > 0 && h > 0) m.projection.fromScreenLocation(
            PointF((insets.left + w - insets.right) / 2, (insets.top + h - insets.bottom) / 2)) else m.cameraPosition.target
        m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(m.cameraPosition).target(target)
            .padding(insets.left.toDouble(), insets.top.toDouble(), insets.right.toDouble(), insets.bottom.toDouble()).build()))
    }

    // Heading-up: compass readings arrive in steps; the map eases toward the latest one every frame
    // along the shortest arc, and stops asking for frames once it has caught up.
    val bearingTarget = remember { MutableStateFlow<Double?>(null) }
    // moveCamera cancels running animations, so the follower waits while centring or framing runs.
    val animating = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val animation = remember {
        object : MapLibreMap.CancelableCallback {
            override fun onCancel() = animating.set(false)
            override fun onFinish() = animating.set(false)
        }
    }
    fun animate(m: MapLibreMap, update: org.maplibre.android.camera.CameraUpdate, ms: Int) {
        animating.set(true)
        m.animateCamera(update, ms, animation)
    }
    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        while (true) {
            val target = bearingTarget.first { it != null }!!
            var last = 0L
            var settled = false
            while (!settled && bearingTarget.value == target) {
                withFrameNanos { now ->
                    val dt = if (last == 0L) 1.0 / 60 else (now - last) / 1e9
                    last = now
                    val current = m.cameraPosition.bearing
                    val delta = ((target - current + 540) % 360) - 180
                    settled = abs(delta) < 0.05
                    if (!settled && !animating.get()) m.moveCamera(CameraUpdateFactory.bearingTo(current + delta * (1 - exp(-dt / 0.12))))
                    if (animating.get()) settled = false
                }
            }
            if (settled) bearingTarget.first { it != target }
        }
    }

    LaunchedEffect(map, commands) {
        val m = map ?: return@LaunchedEffect
        commands.collect { c ->
            when (c) {
                is MapCommand.ZoomBy -> animate(m, CameraUpdateFactory.zoomBy(c.delta), 250)
                MapCommand.ResetNorth -> { bearingTarget.value = null; animate(m, CameraUpdateFactory.bearingTo(0.0), 300) }
                is MapCommand.Rotate -> bearingTarget.value = c.bearing
                // Heading-up centring lands already turned to the latest heading, so nothing jumps after.
                is MapCommand.CenterOn -> animate(m, CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                    .target(LatLng(c.lat, c.lon)).zoom(maxOf(m.cameraPosition.zoom, c.minZoom))
                    .bearing(bearingTarget.value ?: m.cameraPosition.bearing).build()), 450)
                is MapCommand.Frame -> animate(m, 
                    CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(c.north, c.east, c.south, c.west), 24), 450)
            }
        }
    }

    val cover by androidx.compose.animation.core.animateFloatAsState(if (revealed) 0f else 1f,
        androidx.compose.animation.core.tween(450), label = "reveal")
    androidx.compose.foundation.layout.Box(modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.matchParentSize().semantics {
                contentDescription = if (tileRelease != null) "Map: unified tile API" else "Offline map: " + if (pack.origin == PackOrigin.Bundled) "included pack" else "downloaded pack"
            },
        )
        // A SurfaceView ignores alpha, so the map is revealed by fading a mist cover away instead.
        if (cover > 0f) androidx.compose.foundation.layout.Box(Modifier.matchParentSize().graphicsLayer { alpha = cover }
            .background(nz.bushline.app.theme.Alidade.Mist))
    }
}

private fun coverageMask(pack: InstalledPack, basemap: Basemap, imagery: ImageryPack?) =
    AlidadeStyle.shownCoverage(basemap, pack.coverage, imagery?.manifest).maskGeoJson(AlidadeStyle.coverageComponent(basemap))

/**
 * MapLibre decodes each AVIF tile with the platform decoder on its worker threads and keeps decoded
 * tiles in its own viewport-sized cache; ImageryRepository only exposes packs that passed the probe.
 */
private fun addImagery(s: Style, imagery: ImageryPack, basemap: Basemap, overlays: Overlays) {
    s.addSource(RasterSource(AlidadeStyle.IMAGERY_SOURCE, AlidadeStyle.localRasterUrl(imagery.file), imagery.manifest.styleTileSize))
    val visible = AlidadeStyle.isVisible(AlidadeStyle.IMAGERY_LAYER, basemap, overlays)
    s.addLayerBelow(
        RasterLayer(AlidadeStyle.IMAGERY_LAYER, AlidadeStyle.IMAGERY_SOURCE).withProperties(
            PropertyFactory.rasterFadeDuration(0f), PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE),
        ),
        AlidadeStyle.IMAGERY_BELOW,
    )
}

/** New Zealand's mainland and outlying islands. */
private val NZ = LatLngBounds.from(-34.0, 179.0, -47.5, 166.0)

/**
 * The whole country is always reachable: your position or a pasted coordinate may lie outside every
 * installed map, and an empty map there is more honest than a camera that refuses to go. A verified
 * release that serves more than that widens the limit to everything it covers.
 */
private fun cameraLimit(m: MapLibreMap, release: nz.bushline.app.tileapi.VerifiedRelease?) {
    val served = release?.indices?.map { it.layer.bounds }.orEmpty()
    m.setLatLngBoundsForCameraTarget(LatLngBounds.from(
        maxOf(NZ.latitudeNorth, served.maxOfOrNull { it.north } ?: NZ.latitudeNorth),
        maxOf(NZ.longitudeEast, served.maxOfOrNull { it.east } ?: NZ.longitudeEast),
        minOf(NZ.latitudeSouth, served.minOfOrNull { it.south } ?: NZ.latitudeSouth),
        minOf(NZ.longitudeWest, served.minOfOrNull { it.west } ?: NZ.longitudeWest),
    ))
    m.setMinZoomPreference(4.0)
}

private fun configure(m: MapLibreMap, pack: InstalledPack, initial: CameraReadout?) {
    with(m.uiSettings) {
        // Bushline draws its own compass, scale and full source credits.
        isAttributionEnabled = false
        isLogoEnabled = false
        isCompassEnabled = false
        isTiltGesturesEnabled = false
    }
    val b = pack.manifest.bounds
    cameraLimit(m, null)
    m.setMaxZoomPreference(16.5)
    // Reopen where the user left off; the first ever launch starts on the bundled map.
    m.cameraPosition = initial?.let { CameraPosition.Builder().target(LatLng(it.target.lat, it.target.lon)).zoom(it.zoom).bearing(it.bearing).build() }
        ?: CameraPosition.Builder().target(LatLng(b.center.lat, b.center.lon)).zoom(13.2).build()
}

/**
 * [pixelRatio] is the MapView's own ratio: MapLibre reports metres per logical pixel and scales
 * screen points by this ratio in Projection, so dividing gives metres per physical pixel.
 */
private fun readout(m: MapLibreMap, pixelRatio: Float): CameraReadout {
    val p = m.cameraPosition
    val t = p.target ?: LatLng(0.0, 0.0)
    val mpp = m.projection.getMetersPerPixelAtLatitude(t.latitude) / pixelRatio
    return CameraReadout(LatLon(t.latitude, t.longitude), p.zoom, p.bearing, mpp)
}

private fun hitTest(m: MapLibreMap, point: LatLng): MapTap {
    val s = m.projection.toScreenLocation(point)
    // Tracks are a few pixels wide; search a finger-sized box rather than a single point.
    val r = 22f * Resources.getSystem().displayMetrics.density
    val box = RectF(s.x - r, s.y - r, s.x + r, s.y + r)
    if (m.queryRenderedFeatures(box, "position-dot").isNotEmpty()) return MapTap.You
    m.queryRenderedFeatures(box, *UserOverlays.TAPPABLE).firstOrNull()?.getStringProperty("id")?.let { return MapTap.Place(it) }
    val features = m.queryRenderedFeatures(box, *AlidadeStyle.TAPPABLE_LAYERS)
    features.firstOrNull { it.getStringProperty("kind") == "huts" }?.let { return MapTap.Hut(it.getStringProperty("assetId")) }
    features.firstOrNull { it.hasProperty("assetId") }?.let { return MapTap.Track(it.getStringProperty("assetId")) }
    return MapTap.Nothing
}
