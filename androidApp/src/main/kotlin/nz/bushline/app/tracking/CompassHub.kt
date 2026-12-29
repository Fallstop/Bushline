package nz.bushline.app.tracking

import android.content.Context
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nz.bushline.shared.tracking.OrientationSnapshot
import nz.bushline.shared.tracking.ScreenRotation
import nz.bushline.shared.tracking.TrackingClock
import kotlin.math.abs
import kotlin.math.roundToInt

data class LiveCompass(val state: OrientationState = OrientationState.STOPPED, val reading: OrientationSnapshot? = null)

/**
 * Magnetic compass for the heading tape. Main looper only. The owner starts it only while the
 * user wants it and the app is visible, so the sensor never runs in the background.
 */
class CompassHub(private val context: Context, private val clockFactory: () -> TrackingClock) {
    private val _live = MutableStateFlow(LiveCompass())
    val live: StateFlow<LiveCompass> = _live.asStateFlow()
    private var source: AndroidOrientationSource? = null
    private var on = false

    fun setActive(active: Boolean) {
        if (active == on) return
        on = active
        if (active) (source ?: create())?.start(SAMPLING_MICROS) else source?.stop()
    }

    private fun create(): AndroidOrientationSource? {
        val manager = context.getSystemService(SensorManager::class.java)
        val clock = runCatching { clockFactory() }.getOrNull()
        if (manager == null || clock == null) { _live.value = LiveCompass(OrientationState.UNAVAILABLE); return null }
        return AndroidOrientationSource(manager, clock, ::rotation, ::onReading, { s -> _live.value = _live.value.copy(state = s) })
            .also { source = it }
    }

    private fun onReading(r: OrientationSnapshot?) {
        val last = _live.value.reading
        if (r == null || last == null || shows(last, r)) _live.value = _live.value.copy(reading = r)
    }

    private val displays = context.getSystemService(DisplayManager::class.java)

    /**
     * The default display's rotation, which is what ContextCompat.getDisplayOrDefault falls back to for
     * this application context, but without the warning it logged on every sample.
     */
    private fun rotation(): ScreenRotation = when (displays?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
        Surface.ROTATION_90 -> ScreenRotation.ROTATION_90
        Surface.ROTATION_180 -> ScreenRotation.ROTATION_180
        Surface.ROTATION_270 -> ScreenRotation.ROTATION_270
        else -> ScreenRotation.ROTATION_0
    }

    companion object {
        const val SAMPLING_MICROS = 200_000
        fun delta(a: Double, b: Double): Double = ((a - b + 540) % 360) - 180

        /**
         * Whether [next] shows as something else than [last]: a turn of a degree at once, a smaller one or a new
         * margin of error within the second. So a phone that lies still redraws nothing.
         */
        internal fun shows(last: OrientationSnapshot, next: OrientationSnapshot): Boolean {
            if (next.accuracy != last.accuracy || next.screenRotation != last.screenRotation) return true
            val turn = abs(delta(next.magneticHeadingDegrees, last.magneticHeadingDegrees))
            if (turn >= 1.0) return true
            return next.time.elapsedNanos - last.time.elapsedNanos >= 1_000_000_000L &&
                (turn >= 0.2 || next.estimatedHeadingErrorDegrees?.roundToInt() != last.estimatedHeadingErrorDegrees?.roundToInt())
        }
    }
}
