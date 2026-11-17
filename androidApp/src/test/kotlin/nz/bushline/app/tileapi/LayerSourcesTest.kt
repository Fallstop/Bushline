package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LayerSourcesTest {
    private val style = File("src/main/assets/style/alidade.json").readText()

    private fun wired(layers: List<Pair<String, String>>): JsonObject = FakeRelease(layers).use { fake ->
        val origin = fake.server.url("/").toString().replace("localhost", "127.0.0.1").trimEnd('/')
        val release = MetadataClient(OriginHttpTransport("$origin/", true), Files.createTempDirectory("sources").toFile()).refresh()
        Json.parseToJsonElement(LayerSources.wireStyle(style, release, origin)).jsonObject
    }

    private fun ids(style: JsonObject) = style.getValue("layers").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }

    @Test fun satelliteIsWiredDirectlyBeneathTheOceanAndAerial() {
        val s = wired(listOf("aerial" to "avif", "satellite" to "avif", "topo50" to "png", "osm" to "mvt"))
        val sources = s.getValue("sources").jsonObject
        assertTrue("satellite" in sources && "imagery" in sources)
        assertTrue(sources.getValue("satellite").jsonObject.getValue("tiles").jsonArray.single().jsonPrimitive.content.endsWith("/t/satellite/{z}/{x}/{y}"))
        val order = ids(s).filter { it.startsWith("imagery-") && it != "imagery-background" }
        assertEquals(listOf("imagery-satellite-raster", "imagery-sea", "imagery-fallback-raster", "imagery-raster"), order)
        assertFalse("raster Topo50 in a release is not drawn", "topo" in sources || s.toString().contains("/t/topo50/"))
    }

    @Test fun aerialFallbackReusesTheTilesOneZoomLower() {
        val sources = wired(listOf("aerial" to "avif")).getValue("sources").jsonObject
        val aerial = sources.getValue("imagery").jsonObject
        val fallback = sources.getValue("imagery-fallback").jsonObject
        assertEquals(aerial.getValue("tiles"), fallback.getValue("tiles"))
        assertEquals(aerial.getValue("maxzoom").jsonPrimitive.int - 1, fallback.getValue("maxzoom").jsonPrimitive.int)
        assertTrue("attribution" !in fallback)
    }

    @Test fun fallbackStartsWhenRasterCoverFirstRequestsTheFinestLevel() {
        val base = nz.bushline.app.map.TestRelease.NZ.indices.first { it.layer.id == "aerial" }
        for ((size, expected) in listOf(256 to 16.5, 512 to 17.5, 1024 to 18.5)) {
            val index = base.copy(layer = base.layer.copy(tileSize = size))
            val release = nz.bushline.app.map.TestRelease.of(index)
            val wired = Json.parseToJsonElement(LayerSources.wireStyle(style, release, "https://tiles.example")).jsonObject
            val layers = wired.getValue("layers").jsonArray.map { it.jsonObject }
            val fallback = layers.single { it["id"]?.jsonPrimitive?.content == "imagery-fallback-raster" }
            val min = fallback.getValue("minzoom").jsonPrimitive.double
            assertEquals(expected, min, 0.0)
            val sources = wired.getValue("sources").jsonObject
            // Restrict the rendering layer, never the tile source: the underlay still fetches z17.
            val low = sources.getValue("imagery-fallback").jsonObject
            assertEquals(12, low.getValue("minzoom").jsonPrimitive.int)
            assertEquals(17, low.getValue("maxzoom").jsonPrimitive.int)
            assertEquals(sources.getValue("imagery").jsonObject.getValue("tiles"), low.getValue("tiles"))
        }
    }

    @Test fun layersOfUnservedSourcesAreDroppedAndUnknownLayersStayUnwired() {
        val s = wired(listOf("satellite" to "avif", "elevation" to "png"))
        val order = ids(s)
        assertTrue("imagery-satellite-raster" in order)
        assertTrue(order.none { it.startsWith("vec-") || it == "imagery-sea" || it == "imagery-raster" || it == "imagery-fallback-raster" })
        assertTrue("elevation" !in s.getValue("sources").jsonObject)
    }
}
