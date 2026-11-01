package nz.bushline.app.tracking

import android.location.GnssStatus
import android.location.Location
import nz.bushline.shared.tracking.*

/** Primitive seam permits host tests without pretending Android stub Location is hardware. */
data class LocationFields(
    val latitude: Double, val longitude: Double, val elapsedNanos: Long, val wallMillis: Long,
    val provider: String?, val mock: Boolean, val accuracy: Double?, val altitude: Double?,
    val verticalAccuracy: Double?, val speed: Double?, val bearing: Double?,
    val speedAccuracy: Double? = null, val bearingAccuracy: Double? = null,
)

object LocationMapping {
    fun map(fields: LocationFields, bootId: String): PositionFix? {
        if (fields.elapsedNanos < 0 || fields.wallMillis <= 0 || bootId.isBlank()) return null
        if (fields.altitude != null && !fields.altitude.isFinite()) return null
        return PositionFix(fields.latitude, fields.longitude,
            ClockReading(bootId, fields.elapsedNanos, fields.wallMillis), fields.provider.orEmpty(), fields.mock,
            fields.accuracy, fields.altitude?.let { Height(it, HeightDatum.WGS84_ELLIPSOID) },
            fields.verticalAccuracy, fields.speed, fields.bearing, fields.speedAccuracy, fields.bearingAccuracy)
            .takeIf { it.isValid() }
    }

    @Suppress("DEPRECATION")
    fun map(location: Location, bootId: String): PositionFix? = map(LocationFields(
        location.latitude, location.longitude, location.elapsedRealtimeNanos, location.time,
        location.provider, location.isFromMockProvider,
        location.accuracy.toDouble().takeIf { location.hasAccuracy() },
        location.altitude.takeIf { location.hasAltitude() },
        location.verticalAccuracyMeters.toDouble().takeIf { location.hasVerticalAccuracy() && location.hasAltitude() },
        location.speed.toDouble().takeIf { location.hasSpeed() },
        location.bearing.toDouble().takeIf { location.hasBearing() },
        location.speedAccuracyMetersPerSecond.toDouble().takeIf { location.hasSpeedAccuracy() },
        location.bearingAccuracyDegrees.toDouble().takeIf { location.hasBearingAccuracy() },
    ), bootId)

    fun satellites(status: GnssStatus, time: ClockReading): GnssSnapshot = GnssSnapshot(time,
        List(status.satelliteCount) { i ->
            SatelliteSnapshot(status.getSvid(i), constellation(status.getConstellationType(i)), status.usedInFix(i),
                SensorValues.azimuth(status.getAzimuthDegrees(i).toDouble()),
                SensorValues.elevation(status.getElevationDegrees(i).toDouble()),
                SensorValues.nonNegative(status.getCn0DbHz(i).toDouble()),
                if (status.hasCarrierFrequencyHz(i)) status.getCarrierFrequencyHz(i).toDouble()
                    .takeIf { it.isFinite() && it > 0 } else null)
        })
    fun constellation(value: Int): String = when (value) {
        1 -> "GPS"; 2 -> "SBAS"; 3 -> "GLONASS"; 4 -> "QZSS"; 5 -> "BEIDOU"; 6 -> "GALILEO"; 7 -> "IRNSS"
        else -> "UNKNOWN"
    }
}
