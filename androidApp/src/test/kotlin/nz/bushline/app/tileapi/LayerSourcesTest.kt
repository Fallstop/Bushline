package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.assertEquals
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

    @Test fun satelliteIsWiredDirectlyBeneathAerial() {
        val s = wired(listOf("aerial" to "avif", "satellite" to "avif", "topo50" to "png", "osm" to "mvt"))
        val sources = s.getValue("sources").jsonObject
        assertTrue("satellite" in sources && "imagery" in sources)
        assertTrue(sources.getValue("satellite").jsonObject.getValue("tiles").jsonArray.single().jsonPrimitive.content.endsWith("/t/satellite/{z}/{x}/{y}"))
        val order = ids(s)
        assertEquals(order.indexOf("imagery-raster") - 1, order.indexOf("imagery-satellite-raster"))
        assertEquals(order.indexOf("topo-raster") - 1, order.indexOf("imagery-raster"))
    }

    @Test fun satelliteAloneSitsBeneathTopoAndUnknownLayersStayUnwired() {
        val s = wired(listOf("satellite" to "avif", "elevation" to "png"))
        val order = ids(s)
        assertEquals(order.indexOf("topo-raster") - 1, order.indexOf("imagery-satellite-raster"))
        assertTrue("imagery-raster" !in order)
        assertTrue("elevation" !in s.getValue("sources").jsonObject)
    }
}
