package nz.bushline.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.DocMapFiles
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.app.map.TestRelease
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import nz.bushline.app.tileapi.TileInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

private const val TRACK = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:M","geometry":{"type":"MultiLineString",
   "coordinates":[[[173.05,-40.96],[173.06,-40.96]],[[173.07,-40.96],[173.07,-40.95]]]},"properties":{"assetId":"M","name":"Two \"Part\" Track",
   "rawProperties":{"big":"x"}}}]}"""

class AlidadeStyleTest {
    private val template = File("src/main/assets/${AlidadeStyle.TEMPLATE_ASSET}").readText()
    private val origin = "https://tiles.example"
    private val dir = Files.createTempDirectory("doc").toFile()
    private val doc = DocSnapshot(DocFeatures.parseTracks(TRACK), emptyList(), emptyList(), File(dir, "t.geojson"), File(dir, "h.geojson"), null,
        "rev", null, "DOC")
    private val files = DocMapFiles.prepare(doc, File(dir, "map"))
    private val urls = files.values.map { AlidadeStyle.fileUrl(it) }.toSet()
    private val style = AlidadeStyle.build(template, TestRelease.NZ, origin, files)
    private val json = Json.parseToJsonElement(style).jsonObject
    private fun ids(s: String) = Json.parseToJsonElement(s).jsonObject["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }

    @Test fun tilesComeFromTheReleaseAndDocFromItsLocalFiles() {
        val sources = json["sources"]!!.jsonObject
        assertEquals("$origin/v1/r/r1/t/osm/{z}/{x}/{y}", sources["vector"]!!.jsonObject["tiles"]!!.jsonArray.single().jsonPrimitive.content)
        assertFalse("Topo is drawn from its packs, not release tiles", "topo" in sources || style.contains("/t/topo50/"))
        assertEquals(AlidadeStyle.fileUrl(files.getValue("doc-tracks")), sources["doc-tracks"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        assertTrue(AlidadeStyle.build(template, TestRelease.NZ, origin).let { Json.parseToJsonElement(it) }.jsonObject["sources"]!!
            .jsonObject["doc-campsites"]!!.jsonObject["data"] is JsonObject)
        assertEquals("asset://glyphs/{fontstack}/{range}.pbf", json["glyphs"]!!.jsonPrimitive.content)
        assertFalse("no pack files", style.contains("pmtiles://"))
    }

    @Test fun guardAllowsOnlyTheOriginAssetsAndGivenFiles() {
        assertTrue(AlidadeStyle.networkReferences(style, origin, urls).isEmpty())
        assertEquals(urls, AlidadeStyle.networkReferences(style, origin).toSet())
        assertTrue(AlidadeStyle.networkReferences(style, "https://other.example", emptySet()).any { it.startsWith(origin) })
        val remote = template.replace("asset://glyphs/{fontstack}/{range}.pbf", "https://fonts.example/{fontstack}/{range}.pbf")
        assertThrows(IllegalStateException::class.java) { AlidadeStyle.build(remote, TestRelease.NZ, origin) }
        val sprite = template.replaceFirst("\"glyphs\"", "\"sprite\": \"https://sprites.example/s\", \"glyphs\"")
        assertThrows(IllegalStateException::class.java) { AlidadeStyle.build(sprite, TestRelease.NZ, origin) }
    }

    @Test fun withoutAReleaseOnlyTheBundledOverviewDrawsUnderDocAndOverlays() {
        val empty = AlidadeStyle.build(template, null, origin, files)
        val layers = ids(empty)
        val style = Json.parseToJsonElement(empty).jsonObject
        val overview = style.getValue("sources").jsonObject.getValue("vector").jsonObject
        assertEquals("asset://overview/{z}/{x}/{y}.pbf", overview.getValue("tiles").jsonArray.single().jsonPrimitive.content)
        assertTrue(style.getValue("layers").jsonArray.map { it.jsonObject }
            .filter { it["source"]?.jsonPrimitive?.content == "vector" }
            .all { it.getValue("maxzoom").jsonPrimitive.content.toDouble() <= 7.0 })
        assertTrue("vec-earth" in layers)
        assertFalse(layers.any { it.endsWith("-raster") })
        assertFalse(empty.contains(origin))
        assertTrue(layers.containsAll(listOf("background", "doc-track", "doc-hut", "doc-campsite", "position-dot")))
        assertTrue(AlidadeStyle.networkReferences(empty, origin, urls).isEmpty())
    }

    @Test fun rasterLayersStackSatelliteSeaFallbackThenAerialAndTopoIsNotOne() {
        val order = ids(style).filter { it.startsWith("imagery-") && it != "imagery-background" }
        assertEquals(listOf("imagery-satellite-raster", "imagery-sea", "imagery-fallback-raster", "imagery-raster"), order)
        assertTrue(ids(style).none { it == "topo-raster" || it.startsWith("relief-raster") })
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

    @Test fun aMissingOsmTileIsPaperUnderTheLandAndOnlyOnTheOsmMap() {
        val layers = json["layers"]!!.jsonArray.map { it.jsonObject }
        val paper = layers.indexOfFirst { it["id"]!!.jsonPrimitive.content == AlidadeStyle.MISSING_PAPER }
        assertEquals(TileInterceptor.MISSING, layers[paper]["source-layer"]!!.jsonPrimitive.content)
        assertTrue(paper < layers.indexOfFirst { it["id"]!!.jsonPrimitive.content == "vec-earth" })
        assertEquals(listOf(Basemap.Vector), Basemap.entries.filter { AlidadeStyle.isVisible(AlidadeStyle.MISSING_PAPER, it, Overlays()) })
    }

    @Test fun eachBasemapShowsItsOwnLayersAndLowZoomTopoKeepsPlaceNames() {
        val o = Overlays()
        assertTrue(AlidadeStyle.isVisible("topo-water", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("topo-water", Basemap.Vector, o))
        assertTrue(AlidadeStyle.isVisible("topo-place-label", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("topo-place-label", Basemap.Vector, o))
        assertTrue(AlidadeStyle.isVisible("vec-earth", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("vec-place-label", Basemap.Topo, o))
        assertTrue(AlidadeStyle.isVisible("vec-place-label", Basemap.Aerial, o))
        assertTrue(AlidadeStyle.isVisible("imagery-sea", Basemap.Aerial, o))
        assertFalse(AlidadeStyle.isVisible("imagery-raster", Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible("doc-track-label", Basemap.Topo, o.copy(docTracks = false)))
        assertFalse(AlidadeStyle.isVisible("doc-hut", Basemap.Topo, o.copy(huts = false)))
        assertFalse(AlidadeStyle.isVisible("doc-campsite", Basemap.Topo, o.copy(campsites = false)))
        val low = json["layers"]!!.jsonArray.map { it.jsonObject }.single { it["id"]!!.jsonPrimitive.content == "topo-place-label" }
        // The template's value: OSM names show on Topo only when zoomed right out.
        assertEquals(AlidadeStyle.TOPO_FROM, low["maxzoom"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(17.5, AlidadeStyle.maxZoom(Basemap.Aerial), 0.0)
        assertEquals("vector Topo stays sharp", 17.5, AlidadeStyle.maxZoom(Basemap.Topo), 0.0)
        assertEquals(16.5, AlidadeStyle.maxZoom(Basemap.Vector), 0.0)
    }

    @Test fun detailedTopoKeepsTappableHutsWithoutOverprintingTheirNames() {
        val on = Overlays(huts = true)
        for (basemap in Basemap.entries) for (covered in listOf(false, true)) {
            assertTrue(AlidadeStyle.isVisible("doc-hut", basemap, on, covered))
            assertEquals(
                basemap != Basemap.Topo || !covered,
                AlidadeStyle.isVisible("doc-hut-label", basemap, on, covered),
            )
            assertFalse(AlidadeStyle.isVisible("doc-hut-label", basemap, on.copy(huts = false), covered))
        }
    }

    @Test fun mapCopiesOfDocKeepOnlyGeometryIdNameAndClass() {
        val text = files.getValue("doc-tracks").readText()
        assertEquals("""{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"assetId":"M","name":"Two \"Part\" Track","class":"tramp"},""" +
            """"geometry":{"type":"MultiLineString","coordinates":[[[173.05,-40.96],[173.06,-40.96]],[[173.07,-40.96],[173.07,-40.95]]]}}]}""", text)
        assertEquals(files, DocMapFiles.prepare(doc, File(dir, "map")))
    }

    @Test fun hiddenBasemapsAreHiddenInTheJsonSoTheyFetchNothing() {
        fun visibility(s: String) = Json.parseToJsonElement(s).jsonObject["layers"]!!.jsonArray.associate {
            it.jsonObject["id"]!!.jsonPrimitive.content to (it.jsonObject["layout"] as? JsonObject)?.get("visibility")?.jsonPrimitive?.content
        }
        val topo = visibility(AlidadeStyle.build(template, TestRelease.NZ, origin, basemap = Basemap.Topo))
        assertEquals("visible", topo["topo-water"])
        assertEquals("none", topo["imagery-satellite-raster"])
        assertEquals("none", topo["imagery-raster"])
        val aerial = visibility(AlidadeStyle.build(template, TestRelease.NZ, origin, basemap = Basemap.Aerial, overlays = Overlays(huts = false)))
        assertEquals("visible", aerial["imagery-satellite-raster"])
        assertEquals("none", aerial["topo-water"])
        assertEquals("none", aerial["doc-hut"])
    }

    @Test fun aReloadGenerationGivesMapLibreNewTileUrlsThatStillPassTheGuard() {
        val reloaded = AlidadeStyle.build(template, TestRelease.NZ, origin, generation = 2)
        val tiles = Json.parseToJsonElement(reloaded).jsonObject["sources"]!!.jsonObject["vector"]!!.jsonObject["tiles"]!!.jsonArray.single().jsonPrimitive.content
        assertEquals("$origin/v1/r/r1/t/osm/{z}/{x}/{y}#2", tiles)
        assertTrue(AlidadeStyle.networkReferences(reloaded, origin).isEmpty())
    }

    @Test fun tracksAreOneHairlineAtRegionalZoomThenDrawnByClass() {
        val layers = json["layers"]!!.jsonArray.map { it.jsonObject }.associateBy { it["id"]!!.jsonPrimitive.content }
        fun paint(id: String) = layers.getValue(id)["paint"]!!.jsonObject
        val detail = layers.getValue("doc-track-overview")["maxzoom"]!!.jsonPrimitive.content.toDouble()
        for (id in listOf("doc-track", "doc-track-tramp", "doc-track-route")) {
            assertEquals("$id takes over where the overview stops", detail, layers.getValue(id)["minzoom"]!!.jsonPrimitive.content.toDouble(), 0.0)
        }
        assertFalse("formed walks are solid", "line-dasharray" in paint("doc-track"))
        assertTrue("tramping tracks are dashed", "line-dasharray" in paint("doc-track-tramp"))
        assertEquals("routes are dotted", "round", layers.getValue("doc-track-route")["layout"]!!.jsonObject["line-cap"]!!.jsonPrimitive.content)
        assertEquals("""["!",["in",["get","class"],["literal",["walk","route"]]]]""", layers.getValue("doc-track-tramp")["filter"].toString())
        val o = Overlays()
        assertTrue("photos need a paper edge", AlidadeStyle.isVisible(AlidadeStyle.TRACK_HALO, Basemap.Aerial, o))
        assertFalse("printed maps do not", AlidadeStyle.isVisible(AlidadeStyle.TRACK_HALO, Basemap.Topo, o))
        assertFalse(AlidadeStyle.isVisible(AlidadeStyle.TRACK_HALO, Basemap.Vector, o))
        assertFalse(AlidadeStyle.isVisible(AlidadeStyle.TRACK_HALO, Basemap.Aerial, o.copy(docTracks = false)))
        assertEquals("user rasters go under every DOC layer", AlidadeStyle.TRACK_HALO, ids(style).first { it.startsWith("doc-") })
    }

    @Test fun docLinesAreOffOnTopoUntilChosenAndASelectedTrackIsAlwaysDrawn() {
        val auto = Overlays()
        assertFalse("Topo prints the tracks itself", AlidadeStyle.isVisible("doc-track", Basemap.Topo, auto))
        assertFalse(AlidadeStyle.isVisible("doc-track-overview", Basemap.Topo, auto))
        assertTrue("photos have no lines", AlidadeStyle.isVisible("doc-track", Basemap.Aerial, auto))
        assertTrue(AlidadeStyle.isVisible(AlidadeStyle.TRACK_HALO, Basemap.Aerial, auto))
        assertTrue(AlidadeStyle.isVisible("doc-track", Basemap.Vector, auto))
        // A choice made on the Layers page holds on every basemap.
        for (b in Basemap.entries) {
            assertTrue(AlidadeStyle.isVisible("doc-track-label", b, auto.copy(docTracks = true)))
            assertFalse(AlidadeStyle.isVisible("doc-track-label", b, auto.copy(docTracks = false)))
            for (o in listOf(auto, auto.copy(docTracks = false))) AlidadeStyle.SELECTED_TRACK_LAYERS.forEach {
                assertTrue("$it on $b", AlidadeStyle.isVisible(it, b, o))
            }
        }
        assertTrue("huts are unaffected", AlidadeStyle.isVisible("doc-hut", Basemap.Topo, auto))
        assertTrue(AlidadeStyle.isVisible("doc-campsite", Basemap.Topo, auto.copy(docTracks = false)))
        assertEquals("Off on Topo, which prints the tracks itself. Search still finds them",
            nz.bushline.app.panels.docTracksDetail(auto, Basemap.Topo))
        assertEquals("Hidden on every map, as you chose. Search still finds them",
            nz.bushline.app.panels.docTracksDetail(auto.copy(docTracks = false), Basemap.Aerial))
    }

    @Test fun tappableAndSelectedLayersExist() {
        val layers = ids(style).toSet()
        assertTrue(layers.containsAll(AlidadeStyle.SELECTED_TRACK_LAYERS))
        assertTrue(layers.containsAll(AlidadeStyle.TAPPABLE_LAYERS.toList()))
    }

    @Test fun vectorDetailIsNotDrawnUnderARasterBasemapOnceItCovers() {
        val o = Overlays()
        for (b in listOf(Basemap.Topo, Basemap.Aerial)) {
            assertTrue(AlidadeStyle.isVisible("vec-road", b, o))
            assertFalse(AlidadeStyle.isVisible("vec-road", b, o, underRaster = true))
            assertFalse(AlidadeStyle.isVisible("vec-building", b, o, underRaster = true))
            // Land and water stay as the backdrop while raster tiles load.
            assertTrue(AlidadeStyle.isVisible("vec-earth", b, o, underRaster = true))
        }
        assertTrue(AlidadeStyle.isVisible("topo-water", Basemap.Topo, o, underRaster = true))
        assertTrue(AlidadeStyle.isVisible("vec-road", Basemap.Vector, o, underRaster = true))
        val wired = AlidadeStyle.build(template, TestRelease.NZ, origin)
        val from = AlidadeStyle.rasterFrom(wired)
        assertEquals("Topo covers from where its packs draw, not from a release layer", AlidadeStyle.TOPO_FROM, from.getValue(Basemap.Topo), 0.0)
        assertFalse(Basemap.Vector in from)
        val at = from.getValue(Basemap.Topo)
        // Hidden a level above where the raster starts, and shown again half a level before it stops.
        assertFalse(AlidadeStyle.underRaster(at, at + 0.9, was = false))
        assertTrue(AlidadeStyle.underRaster(at, at + 1.0, was = false))
        assertTrue(AlidadeStyle.underRaster(at, at + 0.6, was = true))
        assertFalse(AlidadeStyle.underRaster(at, at + 0.4, was = true))
        assertFalse(AlidadeStyle.underRaster(null, 20.0, was = true))
        fun roads(zoom: Double) = Json.parseToJsonElement(AlidadeStyle.withVisibility(wired, Basemap.Topo, o, zoom)).jsonObject["layers"]!!.jsonArray
            .first { it.jsonObject["id"]!!.jsonPrimitive.content == "vec-road" }.jsonObject["layout"]!!.jsonObject["visibility"]!!.jsonPrimitive.content
        assertEquals("none", roads(at + 2))
        assertEquals("visible", roads(at - 1))
    }
}
