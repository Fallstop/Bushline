package nz.bushline.app.tracking

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import nz.bushline.shared.tracking.*
import kotlin.math.PI

enum class OrientationState { STOPPED, LISTENING, UNAVAILABLE, ERROR }

/** Rotation vector references magnetic north; game rotation vector is deliberately not a fallback. */
class AndroidOrientationSource(
    private val manager: SensorManager,
    private val clock: TrackingClock,
    private val screenRotation: () -> ScreenRotation,
    private val onOrientation: (OrientationSnapshot?) -> Unit,
    private val onState: (OrientationState) -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    var state = OrientationState.STOPPED
        private set
    private var listener: SensorEventListener? = null
    private var generation = 0L
    private var lastTimestamp = -1L

    fun start(samplingPeriodMicros: Int = 100_000) {
        checkThread()
        require(samplingPeriodMicros >= 20_000)
        stop()
        if (state == OrientationState.ERROR) return
        try {
            val sensor = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (sensor == null) { publish(OrientationState.UNAVAILABLE); return }
            val token = generation
            val callback = object : SensorEventListener {
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                override fun onSensorChanged(event: SensorEvent) {
                    if (token != generation || listener == null) return
                    try {
                        val now = clock.now()
                        if (event.timestamp < 0 || event.timestamp <= lastTimestamp ||
                            event.timestamp > now.elapsedNanos || now.elapsedNanos - event.timestamp > 2_000_000_000) return
                        if (event.values.size < 3 || event.values.any { !it.isFinite() }) return
                        val rotation = screenRotation()
                        val matrix = FloatArray(9)
                        val remapped = FloatArray(9)
                        SensorManager.getRotationMatrixFromVector(matrix, event.values)
                        val (x, y) = axes(rotation)
                        if (!SensorManager.remapCoordinateSystem(matrix, x, y, remapped)) return
                        val angles = SensorManager.getOrientation(remapped, FloatArray(3))
                        if (angles.any { !it.isFinite() }) return
                        lastTimestamp = event.timestamp
                        onOrientation(OrientationSnapshot(now.copy(elapsedNanos = event.timestamp),
                            SensorValues.normalizeHeading(angles[0] * 180 / PI), angles[1] * 180 / PI,
                            angles[2] * 180 / PI, accuracy(event.accuracy),
                            SensorValues.headingError(event.values.getOrNull(4)?.toDouble()), rotation))
                    } catch (_: RuntimeException) { stop(); publish(OrientationState.ERROR) }
                }
            }
            listener = callback
            if (!manager.registerListener(callback, sensor, samplingPeriodMicros, handler)) {
                stop(); publish(OrientationState.UNAVAILABLE); return
            }
            publish(OrientationState.LISTENING)
        } catch (_: RuntimeException) { stop(); publish(OrientationState.ERROR) }
    }

    fun stop() {
        checkThread()
        generation++
        var failed = false
        listener?.let {
            try { manager.unregisterListener(it); listener = null } catch (_: RuntimeException) { failed = true }
        }
        lastTimestamp = -1
        onOrientation(null)
        publish(if (failed) OrientationState.ERROR else OrientationState.STOPPED)
    }
    private fun publish(value: OrientationState) { state = value; onState(value) }
    private fun checkThread() { check(Looper.myLooper() == handler.looper) }
    companion object {
        fun axes(rotation: ScreenRotation): Pair<Int, Int> = when (rotation) {
            ScreenRotation.ROTATION_0 -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            ScreenRotation.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            ScreenRotation.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            ScreenRotation.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
        }
        fun accuracy(value: Int): HeadingAccuracy = when (value) {
            SensorManager.SENSOR_STATUS_UNRELIABLE -> HeadingAccuracy.UNRELIABLE
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> HeadingAccuracy.LOW
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> HeadingAccuracy.MEDIUM
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> HeadingAccuracy.HIGH
            else -> HeadingAccuracy.UNKNOWN
        }
    }
}
