package nz.bushline.app.tileapi

import nz.bushline.shared.elevation.DemEncoding
import org.junit.Assert.*
import org.junit.Test

class DemFillTest {
    private val mapbox = DemEncoding(-10000.0, 0.1)

    @Test fun seaLevelIsTheMapboxZeroMetreColour() {
        assertEquals(0x0186A0, DemFill.seaLevel(mapbox))
        assertEquals(0.0, mapbox.height(DemFill.seaLevel(mapbox)), 1e-9)
    }

    @Test fun onlyNoDataPixelsChange() {
        val height = 0xFF000000.toInt() or 0x0190D2
        val argb = intArrayOf(height, 0x000186A0, 0x00000000, 0x80123456.toInt())
        assertTrue(DemFill.fill(argb, DemFill.seaLevel(mapbox)))
        val sea = 0xFF0186A0.toInt()
        assertArrayEquals(intArrayOf(height, sea, sea, sea), argb)
    }

    @Test fun anOpaqueTileIsLeftAlone() {
        val argb = IntArray(4) { 0xFF0186A0.toInt() + it }
        val before = argb.copyOf()
        assertFalse(DemFill.fill(argb, DemFill.seaLevel(mapbox)))
        assertArrayEquals(before, argb)
    }
}
