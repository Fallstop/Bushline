package nz.bushline.spike.terrain

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import earth.worldwind.geom.Angle.Companion.fromDegrees
import earth.worldwind.geom.Position
import earth.worldwind.geom.Vec3
import earth.worldwind.geom.Vec2
import java.util.concurrent.atomic.AtomicReference

fun <T> ActivityScenario<TerrainSpikeActivity>.onMain(block: (TerrainSpikeActivity) -> T): T {
    val result = AtomicReference<T>()
    onActivity { result.set(block(it)) }
    return result.get()
}

fun awaitTrue(timeoutMs: Long, what: String, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (!condition()) {
        check(SystemClock.uptimeMillis() < deadline) { "Timed out after $timeoutMs ms waiting for $what" }
        SystemClock.sleep(50)
    }
}

/** Waits until a terrain frame has been drawn and no further frames are being assembled. */
fun ActivityScenario<TerrainSpikeActivity>.awaitSettled(quietMs: Long = 1500, timeoutMs: Long = 20_000) {
    // Another app's instrumentation on a shared emulator can take the foreground; fail loudly instead of measuring.
    awaitTrue(timeoutMs, "window focus (device contended by another app?)") { onMain { it.hasWindowFocus() } }
    awaitTrue(timeoutMs, "first terrain frame") {
        onMain { it.worldWindow.drawnFrames.get() > 0 && it.worldWindow.engine.frameController.lastTerrains.isNotEmpty() }
    }
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    var last = onMain { it.worldWindow.assembledFrames.get() }
    var quietSince = SystemClock.uptimeMillis()
    while (SystemClock.uptimeMillis() - quietSince < quietMs) {
        check(SystemClock.uptimeMillis() < deadline) { "Renderer never went idle (assembled=$last)" }
        SystemClock.sleep(100)
        val now = onMain { it.worldWindow.assembledFrames.get() }
        if (now != last) { last = now; quietSince = SystemClock.uptimeMillis() }
    }
}

/** Applies a camera, then waits for at least one new frame and for rendering to go idle again. */
fun ActivityScenario<TerrainSpikeActivity>.redrawWith(change: (TerrainSpikeActivity) -> Unit) {
    val drawn = onMain { a -> change(a); a.worldWindow.requestRedraw(); a.worldWindow.drawnFrames.get() }
    awaitTrue(10_000, "redraw") { onMain { it.worldWindow.drawnFrames.get() } > drawn }
    awaitSettled()
}

/** Screen point of the surface actually drawn in the last frame (rendered LOD), not of the DEM height. */
fun TerrainSpikeActivity.renderedSurfaceScreenPoint(latitude: Double, longitude: Double): Pair<Vec2, Double>? {
    val engine = worldWindow.engine
    val point = Vec3()
    val terrain = engine.frameController.lastTerrains.values.firstOrNull() ?: return null
    if (!terrain.surfacePoint(fromDegrees(latitude), fromDegrees(longitude), point)) return null
    val meshAltitude = engine.globe.cartesianToGeographic(point.x, point.y, point.z, Position()).altitude
    val screen = Vec2()
    return if (engine.cartesianToScreenPoint(point, screen)) screen to meshAltitude else null
}

fun TerrainSpikeActivity.screenPointOf(latitude: Double, longitude: Double, altitude: Double): Vec2? {
    val out = Vec2()
    return if (worldWindow.engine.geographicToScreenPoint(Position.fromDegrees(latitude, longitude, altitude), out)) out else null
}
