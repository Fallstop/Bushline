package nz.bushline.shared.doc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [DocFeatures] reads bytes directly; whatever it reads must be what the JSON tree it replaced gave.
 * They part only on files Bushline's pipeline never writes, and then by refusing or accepting a whole
 * file, never by reading a value differently: the tree took numbers in quotes and Java's spellings of
 * them (`+1`, `.5`, `NaN`) and refused a null `quality` or a `rawProperties` that is not an object, and it
 * never looked at the properties of a feature it was going to drop, where the reader refuses a malformed one.
 */
class DocFeaturesParityTest {
    private fun track(geometry: String, properties: String = """{"name":"T"}""", id: String = "\"doc:T\"") =
        """{"type":"Feature","id":$id,"geometry":$geometry,"properties":$properties}"""

    private fun collection(vararg features: String) = """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""

    private fun line(vararg points: String) = """{"type":"LineString","coordinates":[${points.joinToString(",")}]}"""

    private fun same(text: String) {
        assertEquals(TreeDocFeatures.parseTracks(text), DocFeatures.parseTracks(text))
        assertEquals(TreeDocFeatures.parsePoints(text, "Unnamed hut"), DocFeatures.parseHuts(text))
        assertEquals(TreeDocFeatures.parsePoints(text, "Unnamed campsite"), DocFeatures.parseCampsites(text))
    }

    @Test fun numbersReadAsTheTextParserReadsThem() {
        val values = listOf("173.017574", "-40.865264", "0", "-0", "-0.0", "0.1", "1e2", "1.5E-3", "-41", "174.99999999999997",
            "89.123456789012345678", "0.000001", "1.7976931348623157e2", "12345678901234567890e-18", "9007199254740993e-14",
            "123456789012345.6e-13", "0.30000000000000004", "5e-1", "100.000000000000000000000001")
        for (v in values) {
            val text = collection(track(line("[$v,-41.0]", "[173.0,-41.5,$v]")))
            same(text)
            val t = DocFeatures.parseTracks(text).single()
            assertEquals(v.toDouble().toRawBits(), t.parts[0][0].lon.toRawBits(), v)
            assertEquals(v.toDouble().toRawBits(), t.parts[0][1].ele!!.toRawBits(), v)
        }
    }

    @Test fun stringsWithEscapesAndOtherScriptsReadTheSame() {
        same(collection(track(line("[173,-41]", "[173.1,-41]"),
            """{"name":"Te Ara \"Pātaka\" \\ ā\n\ttrack 山","assetId":"A\/1","characteristics":{"WEB \"X\"":["a\\b","é"],"K":"single","N":7,"B":[true,null,1.50]}}""")))
    }

    @Test fun shapesTheTreeToleratedReadTheSame() {
        same(collection())
        same("""{"features":[]}""")
        same("""{"type":"FeatureCollection"}""")
        same(" \n\t{ \"features\" : [ ] }\r\n")
        // Whitespace everywhere, members in any order, members this reader steps over.
        same("""{ "bbox" : [1,2,3,4], "features" : [ { "properties" : { "x" : {"y":[{"z":"}]"}]}, "name" : "N" } ,
            "geometry" : { "coordinates" : [ [ 173.0 , -41.0 ] , [ 173.1 , -41.0 , 12.5 , 99 ] ] , "type" : "LineString" } , "id" : "doc:W" } ] }""")
        // An id that is not text, or missing, and where the asset id comes from then.
        same(collection(track(line("[173,-41]", "[173.1,-41]"), id = "42"),
            track(line("[173,-41]", "[173.1,-41]"), """{"assetId":"ASSET"}""", id = "null"),
            track(line("[173,-41]", "[173.1,-41]"), """{"assetId":7,"name":null}""", id = "{\"a\":1}"),
            track(line("[173,-41]", "[173.1,-41]"), """{}""", id = "[1]")))
        // Features that are not tracks or points, or have too little to be one.
        same(collection(track("null"), track(line("[173,-41]")), track(line()),
            track("""{"type":"Polygon","coordinates":[[[173,-41],[173.1,-41],[173,-41.1],[173,-41]]]}"""),
            track("""{"type":"Point","coordinates":[173.0576,-40.9569,30]}""", """{"name":"Hut","rawProperties":{"SubObjectType":"Great Walk Hut","n":1}}"""),
            track("""{"type":"MultiLineString","coordinates":[[[173,-41],[173.1,-41]],[[173,-41]],[],[[174,-41],[174.1,-41],[174.2,-41]]]}"""),
            """{"type":"Feature","id":"doc:NoProps","geometry":${line("[173,-41]", "[173.1,-41]")}}"""))
        // Members of the properties that are not the shape expected.
        same(collection(track(line("[173,-41]", "[173.1,-41]"),
            """{"characteristics":[1,2],"quality":{"DataCaptureAccuracyStr":{"a":1}},"clipped":"TRUE","rawProperties":{"SubObjectType":5}}"""),
            track(line("[173,-41]", "[173.1,-41]"), """{"characteristics":null,"quality":{"DataCaptureAccuracyStr":"default geometry"},"clipped":true}"""),
            track(line("[173,-41]", "[173.1,-41]"), """{"characteristics":{},"quality":{},"clipped":null}""")))
    }

    @Test fun aRepeatedKeyKeepsItsLastValueAsInATree() {
        same("""{"features":[${track(line("[1,1]", "[2,2]"))}],"features":[${track(line("[173,-41]", "[173.1,-41]"), """{"name":"second"}""")}]}""")
        same(collection("""{"id":"a","id":"doc:b","properties":{"name":"x","name":"y","characteristics":{"K":["1"],"J":["j"],"K":["2"]}},
            "properties":{"name":"last","quality":{"DataCaptureAccuracyStr":"a","DataCaptureAccuracyStr":"b"}},
            "geometry":null,"geometry":${line("[173,-41]", "[173.1,-41]")}}"""))
    }

    @Test fun whatTheTreeRefusedIsStillRefused() {
        val bad = listOf(
            "", "[]", """{"features":{}}""", """{"features":[1]}""", """{"features":[]} x""",
            collection(track(line("[173,-41]", "[173.1]"))),
            collection(track(line("[173,-41]", "[173.1,-41,null]"))),
            collection(track(line("[173,-41]", "[173.1,\"x\"]"))),
            collection(track(line("[173,-41]", "[173.1,-91]"))),
            collection(track("""{"type":"LineString"}""")),
            collection(track("\"LineString\"")),
            collection(track(line("[173,-41]", "[173.1,-41]"), """{"name":"unterminated}""")),
            collection(track(line("[173,-41]", "[173.1,-41]"), """{"clipped":{}}""")),
            collection(track(line("[173,-41]", "[173.1,-41]"), """{"characteristics":{"K":[{}]}}""")),
            collection(track(line("[173,-41]", "[173.1,-41]"))).dropLast(1),
        )
        for (text in bad) {
            assertTrue(runCatching { TreeDocFeatures.parseTracks(text) }.isFailure, "the tree read: $text")
            assertFailsWith<Exception>(text) { DocFeatures.parseTracks(text) }
        }
    }
}
