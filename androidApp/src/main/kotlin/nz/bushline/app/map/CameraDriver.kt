package nz.bushline.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Keep the requested feature visible until a gesture moves the map. Selecting a search result can
 * close the keyboard, shrink the sheet and resize the map during the same camera animation.
 */
class MapFocus(
    private val density: Float,
    private val viewport: android.view.View? = null,
    private val basemap: () -> Basemap = { Basemap.Topo },
    private val release: () -> Unit = {},
) {
    private val standard = intArrayOf(28, 28, 28, 84).map { (it * density).toInt() }
    private val download = intArrayOf(38, 42, 38, 96).map { (it * density).toInt() }
    var target: MapCommand? = null
    var revision = 0L
        private set

    fun userMoved() {
        revision++
        target = null
        release()
    }

    private var region = Nztm.mapRegion
    private var limited: Boolean? = null

    /** Normal panning stays near NZ. An explicit destination or an imported route may be outside
     * every installed layer. Never clamp it to a different place, even as a release arrives. */
    fun setCoverage(m: MapLibreMap, release: VerifiedRelease?, centre: LatLon? = null) {
        val served = release?.indices?.map { it.layer.bounds }.orEmpty()
        val nz = Nztm.mapRegion
        region = BoundingBox(
            minOf(nz.west, served.minOfOrNull { it.west } ?: nz.west),
            minOf(nz.south, served.minOfOrNull { it.south } ?: nz.south),
            maxOf(nz.east, served.maxOfOrNull { it.east } ?: nz.east),
            maxOf(nz.north, served.maxOfOrNull { it.north } ?: nz.north),
        )
        limited = null
        val point = centre ?: m.cameraPosition.target?.wrap()?.let { LatLon(it.latitude, it.longitude) }
        constrain(m, inRegion(target) ?: (point == null || point in region))
    }

    internal fun inRegion(c: MapCommand?): Boolean? = when (c) {
        is MapCommand.CenterOn -> c.lon in region.west..region.east && c.lat in region.south..region.north
        is MapCommand.Frame -> c.west >= region.west && c.south >= region.south && c.east <= region.east && c.north <= region.north
        else -> null
    }

    private fun constrain(m: MapLibreMap, enabled: Boolean) {
        if (limited == enabled) return
        limited = enabled
        m.setLatLngBoundsForCameraTarget(if (enabled) LatLngBounds.from(region.north, region.east, region.south, region.west) else null)
    }

    /** A fit asked for only if something is out of sight. When nothing is, the map and the lock on your position stay. */
    fun needed(m: MapLibreMap, request: MapCommand): Boolean {
        val points = (request as? MapCommand.Frame)?.unlessShown.orEmpty()
        val view = viewport
        if (points.isEmpty() || view == null) return true
        val p = m.cameraPosition.padding ?: DoubleArray(4)
        val shown = points.all {
            val at = m.projection.toScreenLocation(LatLng(it.lat, it.lon))
            onMap(at.x, at.y, view.width, view.height, p)
        }
        if (!shown) release()
        return !shown
    }

    /** On the map itself, clear of the sheet and the instruments. */
    internal fun onMap(x: Float, y: Float, width: Int, height: Int, p: DoubleArray): Boolean =
        x >= p[0] && x <= width - p[2] && y >= p[1] && y <= height - p[3]

    /** A late result cannot override a gesture, another point, or a newer fit of the same bounds. */
    fun accept(request: MapCommand): MapCommand? {
        val c = if (request is MapCommand.Refine) {
            if (target !== request.initial) return null
            request.resolved
        } else request
        if (c !is MapCommand.Rotate) {
            revision++
            target = c.takeIf { it is MapCommand.Frame || it is MapCommand.CenterOn }
        }
        return c
    }

    /** Keep the map still if the profile cursor is readable, even near a
     * frame edge. Reserve the corner covered by the location button. */
    internal fun cursorHidden(x: Float, y: Float, width: Int, height: Int, p: DoubleArray): Boolean {
        val gap = 16 * density
        val right = width - p[2]
        val bottom = height - p[3]
        if (right - p[0] <= 2 * gap || bottom - p[1] <= 2 * gap) return false
        return x < p[0] + gap || x > right - gap || y < p[1] + gap || y > bottom - gap ||
            (x > right - 72 * density && y > bottom - 72 * density)
    }

    fun revealCursor(m: MapLibreMap, at: LatLon): CameraUpdate? {
        val view = viewport ?: return null
        val p = m.cameraPosition.padding ?: DoubleArray(4)
        val screen = m.projection.toScreenLocation(LatLng(at.lat, at.lon))
        if (!cursorHidden(screen.x, screen.y, view.width, view.height, p)) return null
        userMoved()
        accept(MapCommand.CenterOn(at.lat, at.lon, 0.0))
        return fit(m, p)?.let { CameraUpdateFactory.newCameraPosition(it) }
    }

    /** While the keyboard or a sheet is open, never pass more padding than the
     * native viewport can hold. When the sheet settles we refit with the full margins. */
    internal fun fitPadding(p: DoubleArray, width: Int, height: Int, downloading: Boolean): IntArray? {
        val margin = if (downloading) download else standard
        val result = IntArray(4) { p[it].toInt() }
        for (axis in 0..1) {
            val space = (if (axis == 0) width else height) - result[axis] - result[axis + 2]
            if (space < 2) return null
            val extra = margin[axis] + margin[axis + 2]
            val scale = minOf(1.0, space / (2.0 * extra))
            result[axis] += (margin[axis] * scale).toInt()
            result[axis + 2] += (margin[axis + 2] * scale).toInt()
        }
        return result
    }

    /**
     * MapLibre returns the bounds' centre in the padded viewport. When we give back the extra
     * fit margins the centre would move down, hiding a low endpoint behind Locate. Translate
     * just that difference in map pixels, including after a compass rotation.
     */
    internal fun fitCentre(centre: LatLon, zoom: Double, bearing: Double, extraBottomPx: Double): LatLon {
        val ratio = (viewport as? org.maplibre.android.maps.MapView)?.pixelRatio ?: density
        val offset = PI * extraBottomPx / (512 * 2.0.pow(zoom) * ratio)
        val theta = Math.toRadians(bearing)
        val north = asinh(tan(Math.toRadians(centre.lat))) - offset * cos(theta)
        val lon = centre.lon - Math.toDegrees(offset * sin(theta))
        return LatLon(Math.toDegrees(atan(sinh(north))), nz.bushline.shared.geo.Geodesy.longitudeDelta(0.0, lon))
    }

    /** Printed lettering grows with the Topo sheet. Leave context around a short walk, while
     * preserving manual zoom and the exact preview scale for selecting download boundaries. */
    internal fun fitZoom(frame: MapCommand.Frame, zoom: Double): Double =
        if (!frame.download && basemap() == Basemap.Topo) minOf(zoom, 15.0) else zoom

    fun fit(m: MapLibreMap, p: DoubleArray, heading: Double? = null): CameraPosition? {
        inRegion(target)?.let { constrain(m, it) }
        val current = m.cameraPosition
        val bearing = heading ?: current.bearing
        return when (val t = target) {
            is MapCommand.CenterOn -> CameraPosition.Builder(current).target(LatLng(t.lat, t.lon))
                .zoom(maxOf(current.zoom, t.minZoom)).bearing(bearing).padding(p[0], p[1], p[2], p[3]).build()
            is MapCommand.Frame -> {
                val box = LatLngBounds.from(t.north, t.east, t.south, t.west)
                val padding = fitPadding(p, viewport?.width ?: Int.MAX_VALUE, viewport?.height ?: Int.MAX_VALUE, t.download)
                    ?: return null
                val result = m.getCameraForLatLngBounds(box, padding, bearing, 0.0) ?: return null
                val centre = result.target?.wrap() ?: return null
                val shift = (padding[3] - p[3]) - (padding[1] - p[1])
                val zoom = fitZoom(t, result.zoom)
                val adjusted = fitCentre(LatLon(centre.latitude, centre.longitude), zoom, bearing, shift)
                CameraPosition.Builder(result).target(LatLng(adjusted.lat, adjusted.lon)).zoom(zoom)
                    .padding(p[0], p[1], p[2], p[3]).build()
            }
            else -> null
        }
    }
}

/** Carries out [commands] on [map], including the heading-up follower. */
@Composable
fun CameraDriver(map: MapLibreMap?, commands: Flow<MapCommand>, focus: MapFocus) {
    // Heading-up: compass readings arrive in steps; the map eases toward the latest one every frame
    // along the shortest arc, and stops asking for frames once it has caught up.
    val bearingTarget = remember { MutableStateFlow<Double?>(null) }
    // moveCamera cancels running animations, so the follower waits while centring or framing runs.
    val animating = remember { AtomicBoolean(false) }
    val animation = remember {
        object : MapLibreMap.CancelableCallback {
            override fun onCancel() = animating.set(false)
            override fun onFinish() = animating.set(false)
        }
    }
    fun animate(m: MapLibreMap, update: CameraUpdate, ms: Int) {
        // "Remove animations" turns animator scales to zero; MapLibre's camera eases ignore that, so jump instead.
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return m.moveCamera(update)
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

    DisposableEffect(map, focus) {
        val listener = MapLibreMap.OnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) focus.userMoved()
        }
        map?.addOnCameraMoveStartedListener(listener)
        onDispose { map?.removeOnCameraMoveStartedListener(listener) }
    }

    // The dot follows every sample. Move the camera only after a pause,
    // and let a newer command, map gesture or active navigation take priority.
    LaunchedEffect(map, focus) {
        val m = map ?: return@LaunchedEffect
        ProfileMarker.cursor.collectLatest { cursor ->
            if (cursor?.reveal != true) return@collectLatest
            val revision = focus.revision
            delay(180)
            // A second pause may overlap the previous short recenter.
            // Wait for that one to finish so the last point always wins.
            while (revision == focus.revision && animating.get()) withFrameNanos { }
            if (revision == focus.revision && bearingTarget.value == null) {
                focus.revealCursor(m, cursor.at)?.let { animate(m, it, 240) }
            }
        }
    }

    LaunchedEffect(map, commands, focus) {
        val m = map ?: return@LaunchedEffect
        commands.collect { request ->
            if (!focus.needed(m, request)) return@collect
            val c = focus.accept(request) ?: return@collect
            when (c) {
                is MapCommand.Refine -> return@collect // resolved by accept()
                is MapCommand.ZoomBy -> animate(m, CameraUpdateFactory.zoomBy(c.delta), 250)
                MapCommand.ResetNorth -> { bearingTarget.value = null; animate(m, CameraUpdateFactory.bearingTo(0.0), 300) }
                is MapCommand.Rotate -> bearingTarget.value = c.bearing
                is MapCommand.CenterOn, is MapCommand.Frame -> {
                    val fit = focus.fit(m, m.cameraPosition.padding ?: DoubleArray(4), bearingTarget.value) ?: return@collect
                    val update = CameraUpdateFactory.newCameraPosition(fit)
                    if (c is MapCommand.Frame && !c.animate) m.moveCamera(update) else animate(m, update, 450)
                }
            }
        }
    }
}
