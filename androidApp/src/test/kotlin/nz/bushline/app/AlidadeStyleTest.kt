package nz.bushline.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.pack.PackCoverage
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AlidadeStyleTest {
    private val template = File("src/main/assets/${AlidadeStyle.TEMPLATE_ASSET}").readText()
    private val fc = """{"type":"FeatureCollection","features":[]}"""
    private val coverage = PackCoverage.parse(
        """{"components":[{"id":"topo","coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[173.0,-41.02],[173.1,-41.02],[173.1,-40.92],[173.0,-40.92],[173.0,-41.02]]]}}}]}""",
    )
    private val style = AlidadeStyle.build(
        template, File("/data/user/0/nz.bushline.app/files/packs/p/v.pmtiles"), File("/data/user/0/nz.bushline.app/files/packs/p/t.pmtiles"),
        fc, fc, coverage.maskGeoJson("topo"),
    )
    private val json = Json.parseToJsonElement(style).jsonObject

    @Test fun filledStyleIsValidJsonWithLocalSourcesOnly() {
        val sources = json["sources"]!!.jsonObject
        assertEquals("pmtiles://file:///data/user/0/nz.bushline.app/files/packs/p/v.pmtiles", sources["vector"]!!.jsonObject["url"]!!.jsonPrimitive.content)
        assertEquals("asset://glyphs/{fontstack}/{range}.pbf", json["glyphs"]!!.jsonPrimitive.content)
        // Offline guarantee: nothing in the style may point at the network.
        assertFalse(Regex("https?://").containsMatchIn(style))
        assertTrue(AlidadeStyle.networkReferences(style).isEmpty())
    }

    @Test fun styleGuardRejectsNetworkSourcesButNotLinksInsideFeatureProperties() {
        val linked = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"url":"https://www.doc.govt.nz/x"},"geometry":null}]}"""
        AlidadeStyle.build(template, File("/v.pmtiles"), File("/t.pmtiles"), linked, fc, AlidadeStyle.EMPTY)
        val remote = template.replace("asset://glyphs/{fontstack}/{range}.pbf", "https://tiles.example/{fontstack}/{range}.pbf")
        assertThrows(IllegalStateException::class.java) {
            AlidadeStyle.build(remote, File("/v.pmtiles"), File("/t.pmtiles"), fc, fc, AlidadeStyle.EMPTY)
        }
        val json = template.replace("\"url\": \"{{VECTOR_URL}}\"", "\"url\": \"https://tiles.example/v.json\"")
        assertEquals(listOf("https://tiles.example/v.json"), AlidadeStyle.networkReferences(
            json.replace("{{TOPO_URL}}", "pmtiles://file:///t").replace("\"{{COVERAGE}}\"", fc).replace("\"{{DOC_TRACKS}}\"", fc).replace("\"{{DOC_HUTS}}\"", fc)))
    }

    @Test fun everyLayerUsesADeclaredSourceAndBundledFont() {
        val sources = json["sources"]!!.jsonObject.keys
        val fonts = File("src/main/assets/glyphs").listFiles()!!.filter { it.isDirectory }.map { it.name }.toSet()
        for (l in json["layers"]!!.jsonArray.map { it.jsonObject }) {
            val src = l["source"]?.jsonPrimitive?.content
            if (l["type"]!!.jsonPrimitive.content != "background") assertTrue("${l["id"]} source $src", src in sources)
            (l["layout"] as? JsonObject)?.get("text-font")?.jsonArray?.forEach { f ->
                assertTrue("missing glyphs for ${f.jsonPrimitive.content}", f.jsonPrimitive.content in fonts)
                listOf("0-255", "256-511").forEach { r -> assertTrue(File("src/main/assets/glyphs/${f.jsonPrimitive.content}/$r.pbf").isFile) }
            }
        }
    }

    @Test fun coverageMaskHasPackAsHole() {
        val features = Json.parseToJsonElement(coverage.maskGeoJson("topo")).jsonObject["features"]!!.jsonArray
        val outside = features[0].jsonObject["geometry"]!!.jsonObject["coordinates"]!!.jsonArray
        assertEquals(2, outside.size)
        assertEquals("edge", features[1].jsonObject["properties"]!!.jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test fun positionMarkerScalesAccuracyWithZoomAndUnknownAccuracyDrawsNoCircle() {
        val clock = nz.bushline.shared.tracking.ClockReading("b", 1, 1)
        val fix = nz.bushline.shared.tracking.PositionFix(-41.0, 173.05, clock, "gps", false, horizontalAccuracyMetres = 10.0)
        val p = Json.parseToJsonElement(AlidadeStyle.positionGeoJson(fix, fresh = true)).jsonObject["features"]!!.jsonArray[0].jsonObject
        val r0 = p["properties"]!!.jsonObject["r0"]!!.jsonPrimitive.content.toDouble()
        // At zoom 16 one style pixel is about 0.9 m here, so 10 m is about 11 px.
        assertEquals(10.0 / (40_075_016.686 * Math.cos(Math.toRadians(-41.0)) / 512 / 65536), r0 * 65536, 0.01)
        val unknown = AlidadeStyle.positionGeoJson(fix.copy(horizontalAccuracyMetres = null), fresh = false)
        assertTrue(unknown.contains("\"r0\":0.0") && unknown.contains("\"fresh\":false"))
        assertEquals(AlidadeStyle.EMPTY, AlidadeStyle.positionGeoJson(null, true))
    }

    @Test fun visibilityKeepsVectorContextUnderTopoButHidesItsLabels() {
        val o = Overlays()
        assertTrue(AlidadeStyle.isVisible("topo-raster", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("topo-raster", Basemap.Vector, o))
        assertTrue(AlidadeStyle.isVisible("vec-earth", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("vec-place-label", Basemap.Topo, o))
        assertTrue(AlidadeStyle.isVisible("vec-place-label", Basemap.Vector, o))
        assertFalse(AlidadeStyle.isVisible("doc-track-label", Basemap.Topo, o.copy(docTracks = false)))
        assertFalse(AlidadeStyle.isVisible("doc-hut", Basemap.Topo, o.copy(huts = false)))
        assertFalse("coverage shading is retired", AlidadeStyle.isVisible("coverage-mask", Basemap.Topo, o))
    }

    @Test fun selectedTrackLayersExistInTemplate() {
        val ids = json["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet()
        assertTrue(ids.containsAll(AlidadeStyle.SELECTED_TRACK_LAYERS))
        assertTrue(ids.containsAll(AlidadeStyle.TAPPABLE_LAYERS.toList()))
    }
}
