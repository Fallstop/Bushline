package nz.bushline.shared.doc

import kotlin.test.*

class DocCampsiteTest {
    private val campsites = """{"type":"FeatureCollection","features":[
        {"type":"Feature","id":"doc:ABELTASM-CS01","geometry":{"type":"Point","coordinates":[173.02,-40.95]},
         "properties":{"assetId":"ABELTASM-CS01","name":"Anchorage Campsite","kind":"campsites","clipped":false,
           "characteristics":{"WEB_CATEGORY_CAMP":["Great walk"],"WEB_NUM_SITES_NON_POWER":["20"],"WEB_ACCESS_CAMP":["Boat","Foot"],"WEB_ACTIVITIES":[null]},
           "rawProperties":{"SubObjectType":"Great Walk"}}},
        {"type":"Feature","id":"doc:X-CS02","geometry":{"type":"Point","coordinates":[172.0,-41.0]},"properties":{"characteristics":{}}},
        {"type":"Feature","id":"doc:X-CS03","geometry":null,"properties":{"assetId":"X-CS03"}},
        {"type":"Feature","id":"doc:X-CS04","geometry":{"type":"LineString","coordinates":[[1,2],[3,4]]},"properties":{"assetId":"X-CS04"}}]}"""

    @Test fun campsitesParseIntoTheHutShape() {
        val c = DocFeatures.parseCampsites(campsites)
        assertEquals(listOf("Anchorage Campsite", "Unnamed campsite"), c.map { it.name })
        val a = c.first()
        assertEquals("ABELTASM-CS01", a.assetId)
        assertEquals("Great Walk", a.kind)
        assertEquals(-40.95, a.position.lat)
        assertEquals("Great walk", a.first("WEB_CATEGORY_CAMP"))
        assertEquals(listOf("Boat", "Foot"), a.characteristics["WEB_ACCESS_CAMP"])
        assertNull(a.first("WEB_ACTIVITIES"))
        assertEquals("X-CS02", c[1].assetId)
    }

    @Test fun hutsKeepTheirAccessors() {
        val huts = campsites.replace("WEB_CATEGORY_CAMP", "WEB_HUT_BUNKS").replace("WEB_ACCESS_CAMP", "WEB_FACILITIES_HUT")
        val h = DocFeatures.parseHuts(huts)
        assertEquals("Great walk", h.first().bunks)
        assertEquals(listOf("Boat", "Foot"), h.first().facilities)
        assertEquals("Unnamed hut", h[1].name)
    }
}
