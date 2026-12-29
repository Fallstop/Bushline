package nz.bushline.shared.tracking

import kotlinx.serialization.Serializable
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon

@Serializable
enum class HeightDatum { WGS84_ELLIPSOID, MEAN_SEA_LEVEL, NZVD2016, SOURCE_UNKNOWN }

@Serializable
data class Height(val metres: Double, val datum: HeightDatum) {
    init { require(metres.isFinite()) }
}

@Serializable
data class ClockReading(val bootId: String, val elapsedNanos: Long, val wallTimeMillis: Long) {
    init { require(bootId.isNotBlank() && elapsedNanos >= 0 && wallTimeMillis > 0) }
}

fun interface TrackingClock { fun now(): ClockReading }

/** While one rests, positions wander. One this near to the last is no distance walked. */
const val REST_METRES = 3.0

@Serializable
data class PositionFix(
    val latitude: Double,
    val longitude: Double,
    val time: ClockReading,
    val source: String,
    val isMock: Boolean,
    val horizontalAccuracyMetres: Double? = null,
    val altitude: Height? = null,
    val verticalAccuracyMetres: Double? = null,
    val speedMetresPerSecond: Double? = null,
    val bearingDegreesTrue: Double? = null,
    val speedAccuracyMetresPerSecond: Double? = null,
    val bearingAccuracyDegrees: Double? = null,
) {
    val point: LatLon get() = LatLon(latitude, longitude)

    /** [last] as of now, if one is still there by this position; null if one has moved. */
    fun restingAt(last: PositionFix): PositionFix? =
        last.takeIf { Geodesy.distance(it.point, point) <= REST_METRES }?.copy(time = time)

    fun isValid(): Boolean = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        source.isNotBlank() && listOf(horizontalAccuracyMetres, verticalAccuracyMetres,
            speedMetresPerSecond, speedAccuracyMetresPerSecond, bearingAccuracyDegrees)
            .all { it == null || (it.isFinite() && it >= 0) } &&
        (bearingDegreesTrue == null || bearingDegreesTrue in 0.0..<360.0) &&
        (bearingAccuracyDegrees == null || bearingAccuracyDegrees <= 180) &&
        (verticalAccuracyMetres == null || altitude != null)
}

enum class FixRejection { INVALID, OTHER_BOOT, FUTURE, STALE, MOCK, MISSING_ACCURACY, POOR_ACCURACY, OUT_OF_ORDER }

@Serializable
data class FixPolicy(
    val maxAgeNanos: Long = 30_000_000_000,
    val maxAccuracyMetres: Double = 50.0,
    val allowMock: Boolean = false,
) {
    init { require(maxAgeNanos > 0 && maxAccuracyMetres.isFinite() && maxAccuracyMetres > 0) }

    /** Two quality-accepted fixes may still be too far apart to join. Keep both without
     * adding a spurious line to the walk. Allow 15 m/s plus both accuracy radii. */
    fun jump(previous: PositionFix, fix: PositionFix): Boolean {
        val seconds = (fix.time.elapsedNanos - previous.time.elapsedNanos) / 1e9
        val limit = 15.0 * seconds + requireNotNull(previous.horizontalAccuracyMetres) + requireNotNull(fix.horizontalAccuracyMetres)
        return Geodesy.distance(previous.point, fix.point) > limit
    }
    fun reject(fix: PositionFix, now: ClockReading, previous: PositionFix? = null): FixRejection? = when {
        fix.time.bootId != now.bootId -> FixRejection.OTHER_BOOT
        // A delayed callback is not evidence that the current stream lost its fix.
        previous != null && previous.time.bootId == fix.time.bootId &&
            fix.time.elapsedNanos <= previous.time.elapsedNanos -> FixRejection.OUT_OF_ORDER
        !fix.isValid() -> FixRejection.INVALID
        fix.time.elapsedNanos > now.elapsedNanos -> FixRejection.FUTURE
        now.elapsedNanos - fix.time.elapsedNanos > maxAgeNanos -> FixRejection.STALE
        fix.isMock && !allowMock -> FixRejection.MOCK
        fix.horizontalAccuracyMetres == null -> FixRejection.MISSING_ACCURACY
        fix.horizontalAccuracyMetres > maxAccuracyMetres -> FixRejection.POOR_ACCURACY
        else -> null
    }
}
