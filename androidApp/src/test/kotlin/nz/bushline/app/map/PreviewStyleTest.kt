package nz.bushline.app.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.elevation.DemFixture
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PreviewStyleTest {
    private val template = File("src/main/assets/${AlidadeStyle.TEMPLATE_ASSET}").readText()
    private val style = AlidadeStyle.build(template, TestRelease.of(*(TestRelease.NZ.indices + DemFixture.index()).toTypedArray()), "https://tiles.example", basemap = Basemap.Topo)

    @Test fun openingTheSheetKeepsTheSamePreviewAndOnlyMeaningfulChangesInvalidateIt() {
        val camera = CameraReadout(LatLon(-41.290, 174.780), 13.0, 22.0, 4.5)
        val opened = camera.copy(target = LatLon(-41.287, 174.782))
        fun key(c: CameraReadout, relief: Boolean = true, b: Basemap = Basemap.Vector) =
            previewRequest(style, b, relief, c, 112, 72, 3f, 1080)
        assertEquals(key(camera), key(opened))
        assertEquals(key(opened), key(opened.copy(zoom = 12.999999)))
        assertEquals(key(opened, true, Basemap.Aerial), key(opened, false, Basemap.Aerial))
        assertNotEquals(key(opened), key(opened, false))
        assertNotEquals(key(opened), key(opened.copy(screenCentre = opened.target)))
        assertNotEquals(key(opened), key(opened.copy(zoom = 13.1)))
        assertEquals(camera.screenCentre.lat, key(opened).latitude / 1e6, .00002)
        assertEquals(camera.screenCentre.lon, key(opened).longitude / 1e6, .00002)
    }

    @Test fun eachPreviewContainsOnlyItsVisibleLayersAndReferencedSources() {
        for (basemap in Basemap.entries) {
            val root = Json.parseToJsonElement(previewStyle(style, basemap, true)).jsonObject
            val layers = root.getValue("layers").jsonArray.map { it.jsonObject }
            val ids = layers.map { it.getValue("id").jsonPrimitive.content }
            assertFalse(ids.any { it.startsWith("doc-") || it.startsWith("position") })
            assertEquals(basemap == Basemap.Topo, ids.any { it.startsWith("topo-") })
            assertEquals(basemap == Basemap.Aerial, ids.any { it.startsWith("imagery-") })
            assertTrue(layers.all { it.getValue("layout").jsonObject.getValue("visibility").jsonPrimitive.content == "visible" })
            assertEquals(layers.mapNotNull { it["source"]?.jsonPrimitive?.content }.toSet(), root.getValue("sources").jsonObject.keys)
        }
    }

    @Test fun hillshadeOffDropsDemSourceWithoutChangingOtherTileDefinitions() {
        val on = Json.parseToJsonElement(previewStyle(style, Basemap.Vector, true)).jsonObject
        val off = Json.parseToJsonElement(previewStyle(style, Basemap.Vector, false)).jsonObject
        assertTrue(on.getValue("layers").jsonArray.any { it.jsonObject.getValue("id").jsonPrimitive.content.startsWith("relief-vector") })
        assertTrue("dem" in on.getValue("sources").jsonObject)
        assertFalse("dem" in off.getValue("sources").jsonObject)
        assertFalse(off.getValue("layers").jsonArray.any { it.jsonObject.getValue("id").jsonPrimitive.content.startsWith("relief-") })
        val originalSources = Json.parseToJsonElement(style).jsonObject.getValue("sources").jsonObject
        off.getValue("sources").jsonObject.forEach { (id, value) -> assertEquals(originalSources[id], value) }
    }
    @Test fun preparedVariantsAreReusedAcrossPansAndInvalidatedWithTheirSourceStyle() {
        val prepared = PreviewStyles()
        val first = prepared.get(style, Basemap.Aerial, true)
        assertSame(first, prepared.get(style, Basemap.Aerial, true))
        for (map in Basemap.entries) for (relief in listOf(false, true)) {
            assertEquals(previewStyle(style, map, relief), prepared.get(style, map, relief))
        }
        val updated = style.replace("/v1/r/r1/", "/v1/r/r2/")
        val next = prepared.get(updated, Basemap.Aerial, true)
        assertFalse(next.contains("/v1/r/r1/"))
        assertTrue(next.contains("/v1/r/r2/"))
        assertEquals(previewStyle(updated, Basemap.Aerial, true), next)
    }
}
