package nz.bushline.app.elevation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.MapCredits
import nz.bushline.app.map.MapView
import nz.bushline.app.map.ReleaseSources
import nz.bushline.app.map.TestRelease
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReliefTest {
    private val template = File("src/main/assets/${AlidadeStyle.TEMPLATE_ASSET}").readText()
    private val origin = "https://tiles.example"
    private fun style(vararg extra: nz.bushline.shared.tileapi.CellIndex) =
        Json.parseToJsonElement(AlidadeStyle.build(template, TestRelease.of(*(TestRelease.NZ.indices + extra).toTypedArray()), origin)).jsonObject
    private fun ids(s: JsonObject) = s.getValue("layers").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
    private fun layer(s: JsonObject, id: String) = s.getValue("layers").jsonArray.map { it.jsonObject }.first { it.getValue("id").jsonPrimitive.content == id }

    @Test fun demIsSplitSoNoCellTileFallsBackToAnOverviewCliff() {
        val s = style(DemFixture.index())
        val sources = s.getValue("sources").jsonObject
        val cells = sources.getValue("dem").jsonObject
        assertEquals("raster-dem", cells.getValue("type").jsonPrimitive.content)
        assertEquals("mapbox", cells.getValue("encoding").jsonPrimitive.content)
        assertEquals(10, cells.getValue("minzoom").jsonPrimitive.int)
        val overview = sources.getValue("dem-overview").jsonObject
        assertEquals(5 to 9, overview.getValue("minzoom").jsonPrimitive.int to overview.getValue("maxzoom").jsonPrimitive.int)
        assertFalse("attribution" in overview)
        assertEquals(10, layer(s, "relief-vector").getValue("minzoom").jsonPrimitive.int)
        assertEquals(10, layer(s, "relief-vector-overview").getValue("maxzoom").jsonPrimitive.int)
        assertEquals("dem-overview", layer(s, "relief-vector-overview").getValue("source").jsonPrimitive.content)
        assertTrue("vector Topo prints its own relief", ids(s).none { it.startsWith("relief-raster") })
    }

    @Test fun eachDemDecoderHasItsOwnCacheKeyAndReloadGeneration() {
        val release = TestRelease.of(*(TestRelease.NZ.indices + DemFixture.index()).toTypedArray())
        val key = if (nz.bushline.app.BuildConfig.NATIVE_AVIF) "#mask" else "#fill"
        for ((generation, fragment) in listOf(0 to key, 3 to "$key-3")) {
            val sources = Json.parseToJsonElement(AlidadeStyle.build(template, release, origin, generation = generation)).jsonObject.getValue("sources").jsonObject
            for (id in listOf("dem", "dem-overview")) {
                val tiles = sources.getValue(id).jsonObject.getValue("tiles").jsonArray.map { it.jsonPrimitive.content }
                assertTrue("$id: $tiles", tiles.isNotEmpty() && tiles.all { it.endsWith(fragment) })
            }
            val other = sources.values.map { it.jsonObject }.filter { it["type"]?.jsonPrimitive?.content != "raster-dem" && "tiles" in it }
                .flatMap { it.getValue("tiles").jsonArray.map { t -> t.jsonPrimitive.content } }
            assertTrue(other.isNotEmpty() && other.none { "#fill" in it || "#mask" in it })
        }
    }

    @Test fun reliefSitsOverTheBasemapAndUnderLinesAndLabels() {
        val order = ids(style(DemFixture.index()))
        fun at(id: String) = order.indexOf(id).also { assertTrue("$id missing", it >= 0) }
        assertTrue(at("vec-water") < at("relief-vector") && at("relief-vector") < at("vec-stream"))
        assertTrue(at("relief-vector") < at("doc-track-halo"))
        assertTrue(at("relief-vector") < at("section-casing") && at("relief-vector") < at("vec-place-label"))
    }

    @Test fun otherEncodingsAndReleasesWithoutElevationDrawNoRelief() {
        val custom = DemFixture.index(DemFixture.layerJson("""{"encoding":"mapbox","baseShift":0.0,"interval":0.01,"nodata":"alpha0","unit":"metre"}"""))
        listOf(style(custom), style()).forEach { s ->
            assertFalse("dem" in s.getValue("sources").jsonObject)
            assertTrue(ids(s).none { it.startsWith("relief-") })
        }
    }

    @Test fun reliefDrawsOnlyOnOsm() {
        val on = Overlays(); val off = Overlays(hillshade = false)
        assertTrue(AlidadeStyle.isVisible("relief-vector-overview", Basemap.Vector, on))
        listOf("relief-vector", "relief-vector-overview").forEach { id ->
            assertFalse("Topo prints its own", AlidadeStyle.isVisible(id, Basemap.Topo, on))
            assertFalse("photos have their own", AlidadeStyle.isVisible(id, Basemap.Aerial, on))
            Basemap.entries.forEach { b -> assertFalse(AlidadeStyle.isVisible(id, b, off)) }
        }
    }

    @Test fun drawnReliefIsCreditedFromItsMetadata() {
        val release = TestRelease.of(*(TestRelease.NZ.indices + DemFixture.index()).toTypedArray())
        val view = MapView(ReleaseSources.cellBounds(10, DemFixture.BASE_X, DemFixture.Y), 12.0)
        assertTrue(MapCredits.line(release, Basemap.Vector, view, null, relief = true).contains("Elevation: LINZ"))
        assertFalse(MapCredits.line(release, Basemap.Vector, view, null, relief = false).contains("Elevation"))
        assertFalse(MapCredits.line(release, Basemap.Aerial, view, null, relief = true).contains("Elevation"))
        assertFalse("Topo draws its own relief", MapCredits.line(release, Basemap.Topo, view, null, relief = true).contains("Elevation"))
        val credit = MapCredits.credits(release, Basemap.Vector, view, relief = true).first { it.name == "Elevation" }
        assertEquals(2, credit.total)
        assertTrue(credit.drawn)
        assertFalse(MapCredits.credits(release, Basemap.Topo, view, relief = true).first { it.name == "Elevation" }.drawn)
        assertFalse(MapCredits.credits(release, Basemap.Aerial, view, relief = true).first { it.name == "Elevation" }.drawn)
        assertEquals(listOf("CC BY 4.0"), credit.licences)
    }
}
