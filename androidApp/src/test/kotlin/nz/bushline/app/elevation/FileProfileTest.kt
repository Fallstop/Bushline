package nz.bushline.app.elevation

import nz.bushline.app.panels.FileProfile
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileProfileTest {
    /** 4,000 points with a one-point summit that even thinning would skip. */
    private val part = List(4000) { i -> LatLon(-43.5, 170.0 + i * 1e-4, if (i == 1234) 1830.0 else 1000.0 + i * 0.01) }
    private val bare = listOf(LatLon(-43.4, 170.0), LatLon(-43.4, 170.1))

    @Test fun extremesAndReadoutUseEveryPointAndDrawingKeepsTheSummit() {
        val f = FileProfile.of(listOf(part))!!
        assertEquals(1830.0, f.max!!, 0.0)
        val summitAt = nz.bushline.shared.geo.Polyline.length(part.take(1235))
        assertEquals(1830.0, f.heightAt(summitAt)!!, 1e-6)
        assertTrue(f.series().runs.flatten().any { it.second == 1830.0 })
    }

    @Test fun aPartWithoutHeightsIsAGapAndNotJoined() {
        val f = FileProfile.of(listOf(part, bare))!!
        assertTrue(f.hasGaps)
        val s = f.series()
        assertEquals(1, s.gaps.size)
        assertEquals(f.length, s.gaps.single().endInclusive, 1e-6)
        assertNull(f.heightAt(f.length - 10))
        assertNull(FileProfile.of(listOf(bare)))
    }
}
