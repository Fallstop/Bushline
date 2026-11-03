package nz.bushline.app.map

import androidx.compose.runtime.Composable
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

/** Carries out [commands] on [map], including the heading-up follower. */
@Composable
fun CameraDriver(map: MapLibreMap?, commands: Flow<MapCommand>) {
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
                is MapCommand.Frame -> {
                    val update = CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(c.north, c.east, c.south, c.west), 24)
                    if (c.animate) animate(m, update, 450) else m.moveCamera(update)
                }
            }
        }
    }
}
