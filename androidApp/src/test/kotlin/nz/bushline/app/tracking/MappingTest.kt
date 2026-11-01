package nz.bushline.app.tracking

import nz.bushline.shared.tracking.*
import org.junit.Assert.*
import org.junit.Test

class MappingTest {
    private val input = LocationFields(-41.0, 173.0, 1000, 1700000000000, "gps", false,
        null, 20.0, null, null, null)
    @Test fun missingFieldsStayMissingAndAltitudeIsEllipsoidal() {
        val fix = LocationMapping.map(input, "boot")!!
        assertNull(fix.horizontalAccuracyMetres)
        assertNull(fix.verticalAccuracyMetres)
        assertNull(fix.bearingDegreesTrue)
        assertEquals(HeightDatum.WGS84_ELLIPSOID, fix.altitude!!.datum)
        assertEquals(1000L, fix.time.elapsedNanos)
        assertEquals("gps", fix.source)
    }
    @Test fun invalidValuesAndMockFlagAreNotHidden() {
        assertNull(LocationMapping.map(input.copy(accuracy = -1.0), "boot"))
        assertNull(LocationMapping.map(input.copy(latitude = Double.NaN), "boot"))
        assertNull(LocationMapping.map(input.copy(elapsedNanos = -1), "boot"))
        assertNull(LocationMapping.map(input.copy(altitude = Double.NaN), "boot"))
        assertNull(LocationMapping.map(input.copy(provider = null), "boot"))
        assertTrue(LocationMapping.map(input.copy(mock = true), "boot")!!.isMock)
        assertEquals("UNKNOWN", LocationMapping.constellation(99))
    }
    @Test fun rotationMappingsUseAllFourScreenRotations() {
        assertEquals(4, ScreenRotation.entries.map { AndroidOrientationSource.axes(it) }.toSet().size)
        assertEquals(HeadingAccuracy.UNRELIABLE, AndroidOrientationSource.accuracy(0))
        assertEquals(HeadingAccuracy.UNKNOWN, AndroidOrientationSource.accuracy(999))
    }
}
