package nz.bushline.app.imagery

import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.pack.PackCoverage
import nz.bushline.app.shell.AerialText
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ImageryStyleTest {
    private val m = ImageryManifest.parse(ImageryFixtures.committedManifest.readText())

    @Test fun aerialShowsImageryAndLabelsButNotTopo() {
        val o = Overlays()
        assertTrue(AlidadeStyle.isVisible(AlidadeStyle.IMAGERY_LAYER, Basemap.Aerial, o))
        assertFalse(AlidadeStyle.isVisible(AlidadeStyle.IMAGERY_LAYER, Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible(AlidadeStyle.IMAGERY_LAYER, Basemap.Vector, o))
        assertFalse(AlidadeStyle.isVisible("topo-raster", Basemap.Aerial, o))
        assertTrue(AlidadeStyle.isVisible("vec-place-label", Basemap.Aerial, o))
        assertFalse(AlidadeStyle.isVisible("vec-place-label", Basemap.Topo, o))
        assertTrue(AlidadeStyle.isVisible("vec-earth", Basemap.Aerial, o))
    }

    @Test fun aerialIsJudgedByImageryCoverageAndOthersByThePack() {
        val pack = PackCoverage.parse("""{"components":[{"id":"topo","coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[173.0,-41.02],[173.1,-41.02],[173.1,-40.92],[173.0,-40.92],[173.0,-41.02]]]}}}]}""")
        val outsideImagery = LatLon(-41.0, 173.05)
        val aerial = AlidadeStyle.shownCoverage(Basemap.Aerial, pack, m)
        assertEquals(false, aerial.contains(AlidadeStyle.coverageComponent(Basemap.Aerial), outsideImagery))
        assertSame(pack, AlidadeStyle.shownCoverage(Basemap.Topo, pack, m))
        assertEquals(true, pack.contains(AlidadeStyle.coverageComponent(Basemap.Topo), outsideImagery))
        // No ready imagery: unknown, never "inside".
        assertEquals(null, AlidadeStyle.shownCoverage(Basemap.Aerial, pack, null).contains("imagery", outsideImagery))
    }

    @Test fun zoomLimitAndLocalOnlyUrl() {
        assertEquals(17.5, AlidadeStyle.maxZoom(Basemap.Aerial), 0.0)
        assertEquals(16.5, AlidadeStyle.maxZoom(Basemap.Topo), 0.0)
        val f = File(Files.createTempDirectory("s").toFile(), "a.pmtiles").apply { writeBytes(byteArrayOf(1)) }
        assertEquals("pmtiles://file://${f.absolutePath}", AlidadeStyle.localRasterUrl(f))
        assertThrows(IllegalStateException::class.java) { AlidadeStyle.localRasterUrl(File("relative.pmtiles")) }
    }

    @Test fun wordingNamesTheRealLimitAndKeepsSourceResolution() {
        val pack = ImageryPack(m, File("x"))
        assertEquals("Can't decode here", AerialText.card(ImageryState.Unsupported(pack, "r")))
        assertTrue(AerialText.status(ImageryState.Unsupported(pack, "Android's image decoder on this device cannot read AVIF"))
            .contains("cannot read AVIF"))
        assertEquals("Not in this build", AerialText.card(ImageryState.NotIncluded))
        val facts = AerialText.facts(m)
        assertTrue(facts.any { it.startsWith("Source 0.25 m") && it.contains("no added detail") })
        assertTrue(facts.any { it.contains("around Anchorage only") })
    }
}
