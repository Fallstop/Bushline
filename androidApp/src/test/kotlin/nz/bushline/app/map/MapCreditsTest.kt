package nz.bushline.app.map

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.Basemap
import nz.bushline.shared.geo.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MapCreditsTest {
    private val r = TestRelease.NZ
    private val anchorage = MapView(BoundingBox(172.98, -41.0, 173.08, -40.92), 13.0)
    private val wellington = MapView(BoundingBox(174.7, -41.33, 174.85, -41.25), 14.0)
    private val country = MapView(BoundingBox(166.0, -47.5, 179.0, -34.0), 5.0)
    private val demo = DocSnapshot(emptyList(), emptyList(), emptyList(), File("t"), File("h"), null, "rev", null, "DOC", demo = true)

    @Test fun aerialCreditNamesOnlyTheSurveysInView() {
        val line = MapCredits.line(r, Basemap.Aerial, anchorage, null)
        assertEquals("Aerial: Tasman District Council CC BY 4.0 · Satellite: Planet CC BY 4.0 · © OpenStreetMap contributors", line)
        val there = MapCredits.line(r, Basemap.Aerial, wellington, null)
        assertTrue(there.startsWith("Aerial: Wellington City Council"))
        assertFalse(there.contains("Tasman"))
    }

    @Test fun zoomedOutCreditsDropLayersThatDrawNothing() {
        val topo = MapCredits.line(r, Basemap.Topo, country, null)
        assertFalse("Topo50 starts at z8", topo.contains("Topo50"))
        assertEquals("© OpenStreetMap contributors", topo)
        val aerial = MapCredits.line(r, Basemap.Aerial, country.copy(zoom = 11.4), null)
        assertFalse("aerial starts at rounded z12", aerial.contains("Aerial:"))
        assertTrue(MapCredits.line(r, Basemap.Aerial, anchorage.copy(zoom = 11.5), null).startsWith("Aerial:"))
    }

    @Test fun topoCreditUsesTheLicensorAndLicenceFromMetadata() {
        assertEquals("Topo50: Toitū Te Whenua LINZ CC BY 4.0 · © OpenStreetMap contributors · DOC (demo data)",
            MapCredits.line(r, Basemap.Topo, anchorage, demo))
        assertEquals("DOC (demo data)", MapCredits.line(null, Basemap.Topo, anchorage, demo))
        assertEquals("No map loaded", MapCredits.line(null, Basemap.Topo, anchorage, null))
    }

    @Test fun creditsPageListsEveryLayerWithTheShownBasemapFirst() {
        val c = MapCredits.credits(r, Basemap.Aerial, anchorage)
        assertEquals(listOf("Test aerial", "Test satellite", "Test osm", "Test topo50"), c.map { it.name })
        assertEquals("Attribution of aerial", c[0].attribution)
        // Two sources or fewer are always listed in full.
        assertEquals(2, c[0].inView.size)
        assertEquals(listOf("CC BY 4.0"), c[0].licences)
        assertTrue(c[0].drawn)
        assertFalse("Aerial does not draw Topo50", c[3].drawn)
        assertFalse("aerial photos start at z12", MapCredits.credits(r, Basemap.Aerial, country)[0].drawn)
    }

    @Test fun layersPageSaysWhatIsCoveredAndWhatIsHere() {
        val aerial = LayerFacts.of(r, Basemap.Aerial, anchorage)
        assertEquals("In view: Tasman 0.25m Rural Aerial Photos (2024-2025) · 0.25 m source · Dec 2024 – Mar 2025", aerial.here)
        assertEquals("Aerial photos in 2 map cells (up to 100 km²) from 2 surveys; 10 m satellite, Sep 2025 – Apr 2026 elsewhere", aerial.coverage)
        assertEquals("Here: 10 m satellite, Sep 2025 – Apr 2026. Zoom in for aerial photos", LayerFacts.of(r, Basemap.Aerial, country).here)
        assertEquals("In view: BQ25 Tākaka · v1-06", LayerFacts.of(r, Basemap.Topo, anchorage).here)
        assertEquals("Zoomed out: OpenStreetMap until Topo50 starts", LayerFacts.of(r, Basemap.Topo, country).here)
        assertEquals("OpenStreetMap as of 31 Oct 2026 · whole country", LayerFacts.of(r, Basemap.Vector, anchorage).coverage)
        assertEquals("No map data on this phone yet.", LayerFacts.of(null, Basemap.Topo, anchorage).coverage)
    }

    @Test fun sourcesAreParsedOncePerLayerIdentityNotPerObject() {
        val layer = MapCredits.index(r, "aerial")!!.layer
        val again = layer.copy(original = layer.original)
        assertTrue(ReleaseSources.of(layer) === ReleaseSources.of(again))
    }

    @Test fun resolutionKeepsTheSourceFigure() {
        assertEquals("0.075 m", MapCredits.resolution(0.075))
        assertEquals("0.25 m", MapCredits.resolution(0.25))
        assertEquals("10 m", MapCredits.resolution(10.0))
        assertEquals("ODbL", MapCredits.licence("ODbL-1.0"))
        assertEquals("CC BY-SA 4.0", MapCredits.licence("CC-BY-SA-4.0"))
    }

    @Test fun cellAreaMatchesTheSphere() {
        // A z12 cell near Anchorage is about 7.4 km by 7.4 km.
        assertEquals(54.4, ReleaseSources.cellAreaKm2(12, 2559), 1.0)
        // Web Mercator stops at 85.05°, so the whole grid is sin(85.05°) of the sphere.
        val whole = (0 until 4).sumOf { y -> ReleaseSources.cellAreaKm2(2, y) } * 4
        assertEquals(4 * Math.PI * 6371.007 * 6371.007 * Math.sin(Math.toRadians(85.0511)), whole, 100.0)
    }
}
