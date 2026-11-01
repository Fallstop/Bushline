package nz.bushline.app.tracking

import android.hardware.GeomagneticField
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.HeadingAccuracy
import nz.bushline.shared.tracking.OrientationSnapshot

/** The phone's heading against true north, so it can share the map's true-north tape. */
data class TrueHeading(val degrees: Double, val magnetic: Double, val declination: Double, val reliable: Boolean, val errorDegrees: Double?)

object TrueNorth {
    /**
     * Declination from Android's built-in World Magnetic Model at [at] (about +21° to +25° across
     * New Zealand). Accurate to a fraction of a degree away from local magnetic anomalies.
     */
    fun declination(at: LatLon, altitudeMetres: Double = 0.0, millis: Long = System.currentTimeMillis()): Double =
        GeomagneticField(at.lat.toFloat(), at.lon.toFloat(), altitudeMetres.toFloat(), millis).declination.toDouble()

    fun of(reading: OrientationSnapshot?, at: LatLon?): TrueHeading? {
        reading ?: return null
        at ?: return null
        val d = declination(at)
        return TrueHeading(Geodesy.normalizeDegrees(reading.magneticHeadingDegrees + d), reading.magneticHeadingDegrees, d,
            reading.accuracy != HeadingAccuracy.UNRELIABLE, reading.estimatedHeadingErrorDegrees)
    }
}
