package nz.bushline.app.imagery

import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The committed manifest is what the APK stages; these hold without the (uncommitted) archive. */
class ImageryManifestTest {
    private val text = ImageryFixtures.committedManifest.readText()
    private val m = ImageryManifest.parse(text)

    @Test fun committedManifestIsTheTestedAvifPackWithHonestSourceFacts() {
        assertNull(ImageryBinding.problem(m))
        assertEquals("avif", m.tileType)
        assertEquals(12 to 18, m.minZoom to m.maxZoom)
        assertEquals(512, m.component.tileSize)
        assertEquals(256, m.styleTileSize)
        assertEquals(0.25, m.sourceResolutionMetres, 0.0)
        assertTrue("z18 must be at least as fine as the source", m.maxZoomGroundMetresPerPx < m.sourceResolutionMetres)
        assertTrue(m.sourceKind.startsWith("aerial photographs"))
        assertFalse(m.sourceKind.contains("satellite imagery") && !m.sourceKind.contains("not satellite"))
        assertEquals("6 December 2024 – 27 March 2025", m.captureNz)
        assertTrue(m.attribution.contains("CC BY 4.0"))
        assertEquals(3, m.colourChecks.size)
        assertEquals(18, m.probe.z)
    }

    @Test fun coverageIsThePolygonNotTheWholeMapPack() {
        val c = m.coverage
        val hut = LatLon(-40.956914077765, 173.057666828239)
        assertEquals(true, c.contains(ImageryManifest.COMPONENT, hut))
        assertEquals(false, c.contains(ImageryManifest.COMPONENT, LatLon(-40.955, 173.035)))
        assertEquals(false, c.contains(ImageryManifest.COMPONENT, LatLon(-41.0, 173.05)))
        assertTrue("area ${m.coverageAreaKm2}", m.coverageAreaKm2 in 6.0..7.0)
    }

    @Test fun bindingRejectsOtherFormatsAndUntestedBytes() {
        assertEquals("imagery tiles are not uncompressed AVIF", ImageryBinding.problem(m.copy(tileType = "png")))
        assertEquals("imagery tiles are not @2x for their style tile size", ImageryBinding.problem(m.copy(styleTileSize = 512)))
        assertEquals("this imagery has not been tested with this version of Bushline", ImageryBinding.problem(m, tested = emptySet()))
    }

    @Test fun malformedManifestsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { ImageryManifest.parse(text.replace("\"manifestVersion\": 1", "\"manifestVersion\": 2")) }
        assertThrows(Exception::class.java) { ImageryManifest.parse(text.replace("\"validCoverage\"", "\"otherCoverage\"")) }
    }
}
