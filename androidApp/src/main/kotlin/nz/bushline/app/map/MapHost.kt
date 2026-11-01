package nz.bushline.app.map

import android.content.ComponentCallbacks2
import android.content.res.Resources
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
    data object Nothing : MapTap
}

/** Insets in physical pixels that the map should keep clear when centring and framing. */
data class MapInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/** Live features drawn above the pack: all GeoJSON strings built by [AlidadeStyle]. */
data class MapOverlayData(
    val section: String = AlidadeStyle.EMPTY,
    val position: String = AlidadeStyle.EMPTY,
    val available: String = AlidadeStyle.EMPTY,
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
    onCamera: (CameraReadout) -> Unit,
    onTap: (MapTap) -> Unit,
    modifier: Modifier = Modifier,
    live: MapOverlayData = MapOverlayData(),
    imagery: ImageryPack? = null,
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
            mapView.onDestroy()
            onDestroyed()
        }
    }

    LaunchedEffect(mapView, pack, tileRelease) {
        val m = suspendCancellableCoroutine { cont -> mapView.getMapAsync { cont.resume(it) } }
        configure(m, pack, tileRelease)
        val ratio = mapView.pixelRatio
        m.addOnCameraMoveListener { cameraCallback(readout(m, ratio)) }
        m.addOnCameraIdleListener { cameraCallback(readout(m, ratio)) }
        m.addOnMapClickListener { point -> tapCallback(hitTest(m, point)); true }
        val localJson = AlidadeStyle.build(
            template = context.assets.open(AlidadeStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() },
            vector = pack.file("vector"), topo = pack.file("topo"),
            tracksGeoJson = pack.file("doc-tracks").readText(), hutsGeoJson = pack.file("doc-huts").readText(),
            coverageGeoJson = coverageMask(pack, basemap, imagery),
        )
        val json = tileRelease?.let { nz.bushline.app.tileapi.LayerSources.wireStyle(localJson, it, tileRuntime.renderOrigin) } ?: localJson
        style = suspendCancellableCoroutine { cont -> m.setStyle(Style.Builder().fromJson(json)) { cont.resume(it) } }
        map = m
        cameraCallback(readout(m, ratio))
    }

    // Imagery may finish installing after the style loads, so it is added to the live style.
    LaunchedEffect(style, imagery) {
        val s = style ?: return@LaunchedEffect
        if (imagery != null && s.getSource(AlidadeStyle.IMAGERY_SOURCE) == null) addImagery(s, imagery, basemap, overlays)
    }

    LaunchedEffect(map, basemap) { map?.setMaxZoomPreference(AlidadeStyle.maxZoom(basemap)) }

    LaunchedEffect(style, basemap, overlays, imagery) {
        val s = style ?: return@LaunchedEffect
        for (layer in s.layers) {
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

    LaunchedEffect(style, selectedTrackAssetId) {
        val s = style ?: return@LaunchedEffect
        val filter = Expression.eq(Expression.get("assetId"), Expression.literal(selectedTrackAssetId.orEmpty()))
        AlidadeStyle.SELECTED_TRACK_LAYERS.forEach { s.getLayerAs<LineLayer>(it)?.setFilter(filter) }
    }

    LaunchedEffect(map, insets) {
        map?.easeCamera(CameraUpdateFactory.paddingTo(insets.left.toDouble(), insets.top.toDouble(),
            insets.right.toDouble(), insets.bottom.toDouble()), 220)
    }

    LaunchedEffect(map, commands) {
        val m = map ?: return@LaunchedEffect
        commands.collect { c ->
            when (c) {
                is MapCommand.ZoomBy -> m.animateCamera(CameraUpdateFactory.zoomBy(c.delta), 250)
                MapCommand.ResetNorth -> m.animateCamera(CameraUpdateFactory.bearingTo(0.0), 300)
                is MapCommand.CenterOn -> m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                    .target(LatLng(c.lat, c.lon)).zoom(maxOf(m.cameraPosition.zoom, c.minZoom)).build()), 450)
                is MapCommand.Frame -> m.animateCamera(
                    CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(c.north, c.east, c.south, c.west), 24), 450)
            }
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier.semantics {
            contentDescription = if (tileRelease != null) "Map: unified tile API" else "Offline map: " + if (pack.origin == PackOrigin.Bundled) "included pack" else "downloaded pack"
        },
    )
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

private fun configure(m: MapLibreMap, pack: InstalledPack, release: nz.bushline.app.tileapi.VerifiedRelease?) {
    with(m.uiSettings) {
        // Bushline draws its own compass, scale and full source credits.
        isAttributionEnabled = false
        isLogoEnabled = false
        isCompassEnabled = false
        isTiltGesturesEnabled = false
    }
    val b = pack.manifest.bounds
    val limit = b.expandedBy(0.08)
    // A verified release can cover far more than the bundled pack, so let the camera reach all of it.
    val served = release?.indices?.map { it.layer.bounds }?.takeIf { it.isNotEmpty() }
    if (served != null) {
        m.setLatLngBoundsForCameraTarget(LatLngBounds.from(served.maxOf { it.north }, served.maxOf { it.east }, served.minOf { it.south }, served.minOf { it.west }))
        m.setMinZoomPreference(4.0)
    } else {
        m.setLatLngBoundsForCameraTarget(LatLngBounds.from(limit.north, limit.east, limit.south, limit.west))
        m.setMinZoomPreference(9.0)
    }
    m.setMaxZoomPreference(16.5)
    m.cameraPosition = CameraPosition.Builder().target(LatLng(b.center.lat, b.center.lon)).zoom(13.2).build()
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
    val features = m.queryRenderedFeatures(RectF(s.x - r, s.y - r, s.x + r, s.y + r), *AlidadeStyle.TAPPABLE_LAYERS)
    features.firstOrNull { it.getStringProperty("kind") == "huts" }?.let { return MapTap.Hut(it.getStringProperty("assetId")) }
    features.firstOrNull { it.hasProperty("assetId") }?.let { return MapTap.Track(it.getStringProperty("assetId")) }
    return MapTap.Nothing
}
