package nz.bushline.shared.tracking

import kotlin.math.PI

data class SatelliteSnapshot(
    val svid: Int,
    val constellation: String,
    val usedInFix: Boolean,
    val azimuthDegrees: Double?,
    val elevationDegrees: Double?,
    val cn0DbHz: Double?,
    val carrierFrequencyHz: Double?,
)

data class GnssSnapshot(val time: ClockReading, val satellites: List<SatelliteSnapshot>) {
    val visibleCount get() = satellites.size
    val usedCount get() = satellites.count { it.usedInFix }
    fun isFresh(now: ClockReading, maxAgeNanos: Long = 10_000_000_000) = fresh(time, now, maxAgeNanos)
}

enum class HeadingAccuracy { UNRELIABLE, LOW, MEDIUM, HIGH, UNKNOWN }
enum class ScreenRotation { ROTATION_0, ROTATION_90, ROTATION_180, ROTATION_270 }

data class OrientationSnapshot(
    val time: ClockReading,
    val magneticHeadingDegrees: Double,
    val pitchDegrees: Double,
    val rollDegrees: Double,
    val accuracy: HeadingAccuracy,
    val estimatedHeadingErrorDegrees: Double?,
    val screenRotation: ScreenRotation,
) {
    fun isFresh(now: ClockReading, maxAgeNanos: Long = 2_000_000_000) = fresh(time, now, maxAgeNanos)
}

internal fun fresh(time: ClockReading, now: ClockReading, maxAge: Long) =
    maxAge >= 0 && time.bootId == now.bootId && time.elapsedNanos <= now.elapsedNanos &&
        now.elapsedNanos - time.elapsedNanos <= maxAge

object SensorValues {
    fun nonNegative(value: Double?) = value?.takeIf { it.isFinite() && it >= 0 }
    fun azimuth(value: Double) = value.takeIf { it in 0.0..<360.0 }
    fun elevation(value: Double) = value.takeIf { it in -90.0..90.0 }
    fun headingError(radians: Double?) = radians?.takeIf { it.isFinite() && it in 0.0..PI }?.let { it * 180 / PI }
    fun normalizeHeading(degrees: Double) = ((degrees % 360) + 360) % 360
}
