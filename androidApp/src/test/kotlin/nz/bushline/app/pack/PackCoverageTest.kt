package nz.bushline.app.pack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.pack.PackManifest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PackCoverageTest {
    // An L-shaped component: its bbox would wrongly claim the missing north-east quarter.
    private val lShape = PackCoverage.parse("""{"components":[
        {"id":"topo","coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[0,0],[2,0],[2,1],[1,1],[1,2],[0,2],[0,0]]]}}},
        {"id":"doc-tracks","coverage":{"type":"individual-feature-geometries","spatialFilterBbox":[0,0,2,2]}},
        {"id":"vector","coverage":{"validCoverage":{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,1],[0,0]],[[0.4,0.4],[0.6,0.4],[0.6,0.6],[0.4,0.6],[0.4,0.4]]]]}}}
    ]}""")

    @Test fun partialPolygonIsNotTreatedAsItsBoundingBox() {
        assertEquals(true, lShape.contains("topo", LatLon(0.5, 0.5)))
        assertEquals(true, lShape.contains("topo", LatLon(1.5, 0.5)))
        assertEquals(false, lShape.contains("topo", LatLon(1.5, 1.5)))
    }

    @Test fun holesAreOutsideAndComponentsWithoutPolygonsAreUnknown() {
        assertEquals(false, lShape.contains("vector", LatLon(0.5, 0.5)))
        assertEquals(true, lShape.contains("vector", LatLon(0.2, 0.2)))
        assertNull(lShape.contains("doc-tracks", LatLon(0.5, 0.5)))
        assertFalse(lShape.isKnown("doc-tracks"))
        assertNull(PackCoverage.parse("not json").contains("topo", LatLon(0.0, 0.0)))
    }

    @Test fun maskDimsOutsideAndInsideHolesWithEdgesForEveryRing() {
        val f = Json.parseToJsonElement(lShape.maskGeoJson("vector")).jsonObject["features"]!!.jsonArray.map { it.jsonObject }
        val roles = f.map { it["properties"]!!.jsonObject["role"]!!.jsonPrimitive.content }
        assertEquals(listOf("outside", "outside", "edge", "edge"), roles)
        // Unknown coverage: only the world polygon, so nothing is shown as covered.
        val unknown = Json.parseToJsonElement(lShape.maskGeoJson("doc-tracks")).jsonObject["features"]!!.jsonArray
        assertEquals(1, unknown.size)
        assertEquals(1, unknown[0].jsonObject["geometry"]!!.jsonObject["coordinates"]!!.jsonArray.size)
    }

    @Test fun realFixtureCoverageComesFromItsComponentPolygons() {
        val root = System.getProperty("user.dir").let { File(it).parentFile }
        val manifest = File(root, "data/anchorage/manifest.json").takeIf { it.isFile } ?: return
        val c = PackCoverage.parse(manifest.readText())
        assertTrue(c.isKnown("topo") && c.isKnown("vector"))
        assertEquals(true, c.contains("topo", LatLon(-40.97, 173.05)))
        // The Topo50 crop stops a few metres inside the bbox's east edge.
        assertEquals(false, c.contains("topo", LatLon(-40.97, 173.099997)))
        assertEquals(true, c.contains("vector", LatLon(-40.97, 173.099997)))
        assertEquals(Readiness.READY, RenderBinding.evaluate(PackManifest.parse(manifest.readText()), File(root, "androidApp/src/main/assets")::assetExists))
    }
}

private fun File.assetExists(path: String) = resolve(path).isFile
