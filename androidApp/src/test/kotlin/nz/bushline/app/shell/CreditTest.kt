package nz.bushline.app.shell

import nz.bushline.app.map.MapView
import nz.bushline.app.map.TestRelease
import nz.bushline.shared.geo.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Test

class CreditTest {
    private val anchorage = MapView(BoundingBox(172.98, -41.0, 173.08, -40.92), 13.0)

    @Test fun namesWhoDrawsTheViewByShortNameWithDocAfterTheBasemap() {
        assertEquals(listOf("LINZ", "OpenStreetMap", "DOC"), Credit.names(TestRelease.NZ, Basemap.Topo, anchorage, doc = true, relief = false))
        assertEquals("© LINZ, OpenStreetMap, DOC", Credit.line(Credit.names(TestRelease.NZ, Basemap.Topo, anchorage, doc = true, relief = false)))
        assertEquals(listOf("Tasman District Council", "Planet", "OpenStreetMap"),
            Credit.names(TestRelease.NZ, Basemap.Aerial, anchorage, doc = false, relief = false))
    }

    @Test fun withNoMapOnlyDocIsCredited() {
        assertEquals("© DOC", Credit.line(Credit.names(null, Basemap.Topo, anchorage, doc = true, relief = false)))
    }
}
