package nz.bushline.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import nz.bushline.app.shell.MapCommand
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp

/**
 * The box last framed, kept until the person moves the map. A sheet that settles just after a
 * frame changes the padding; the box is then fitted again instead of being left under the sheet.
 */
class FramedBox(density: Float) {
    @Volatile var bounds: LatLngBounds? = null
    /** Clear space inside the padding; the bottom also clears the ruler and credit line riding the sheet. */
    val margin = intArrayOf(16, 16, 16, 64).map { (it * density).toInt() }.toIntArray()

    /** A camera that shows [box] inside the padding [p] (left, top, right, bottom), keeping that padding. */
    fun fit(m: MapLibreMap, box: LatLngBounds, p: DoubleArray): CameraPosition? =
        m.getCameraForLatLngBounds(box, IntArray(4) { (p[it] + margin[it]).toInt() }, m.cameraPosition.bearing, 0.0)
            ?.let { CameraPosition.Builder(it).padding(p[0], p[1], p[2], p[3]).build() }
}

/** Carries out [commands] on [map], including the heading-up follower. */
@Composable
fun CameraDriver(map: MapLibreMap?, commands: Flow<MapCommand>, framed: FramedBox) {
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

    DisposableEffect(map) {
        val listener = MapLibreMap.OnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) framed.bounds = null
        }
        map?.addOnCameraMoveStartedListener(listener)
        onDispose { map?.removeOnCameraMoveStartedListener(listener) }
    }

    LaunchedEffect(map, commands) {
        val m = map ?: return@LaunchedEffect
        commands.collect { c ->
            if (c !is MapCommand.Frame && c !is MapCommand.Rotate) framed.bounds = null
            when (c) {
                is MapCommand.ZoomBy -> animate(m, CameraUpdateFactory.zoomBy(c.delta), 250)
                MapCommand.ResetNorth -> { bearingTarget.value = null; animate(m, CameraUpdateFactory.bearingTo(0.0), 300) }
                is MapCommand.Rotate -> bearingTarget.value = c.bearing
                // Heading-up centring lands already turned to the latest heading, so nothing jumps after.
                is MapCommand.CenterOn -> animate(m, CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                    .target(LatLng(c.lat, c.lon)).zoom(maxOf(m.cameraPosition.zoom, c.minZoom))
                    .bearing(bearingTarget.value ?: m.cameraPosition.bearing).build()), 450)
                is MapCommand.Frame -> {
                    // newLatLngBounds would replace the sheet's padding; fitting inside it keeps the box above the sheet.
                    val box = LatLngBounds.from(c.north, c.east, c.south, c.west)
                    framed.bounds = box
                    val fit = framed.fit(m, box, m.cameraPosition.padding ?: DoubleArray(4)) ?: return@collect
                    val update = CameraUpdateFactory.newCameraPosition(fit)
                    if (c.animate) animate(m, update, 450) else m.moveCamera(update)
                }
            }
        }
    }
}
