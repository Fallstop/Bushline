package nz.bushline.shared.doc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The 2026-11-26 guide: walks with DOC's lines and pins, walk alerts with fetch times. Older guides must still read. */
class DocGuideWalksTest {
    private fun feature(id: String, geometry: String, props: String) =
        """{"geometry":$geometry,"id":"$id","properties":{$props},"type":"Feature"}"""

    private val walks = """{"features":[""" + listOf(
        feature("doc-walk:multi", """{"coordinates":[[[172.0,-41.0],[172.01,-41.0]],[[172.02,-41.01],[172.03,-41.02,12.5]]],"type":"MultiLineString"}""",
            """"difficulty":"Easy","distance":"800 m","kind":"walk","marker":[172.5,-41.5],"mtb":{"difficulty":"Advanced","durationCategory":["Under 4 hours"],"time":"1 hr"},"name":"Multi","time":"1 hr","wheelchairs":true"""),
        feature("doc-walk:single", """{"type":"LineString","coordinates":[[171.0,-42.0],[171.0,-42.01],[171.0,-42.02]]}""", """"kind":"walk","name":"Single""""),
        feature("doc-walk:point", """{"coordinates":[170.0,-43.0],"type":"Point"}""", """"kind":"walk","marker":[170.0,-43.0],"name":"Pinned""""),
        feature("doc-walk:old", """{"coordinates":[169.0,-44.0],"type":"Point"}""", """"kind":"walk","name":"Old point""""),
        feature("doc-walk:none", "null", """"kind":"walk","name":"Nowhere""""),
        feature("doc-walk:polygon", """{"coordinates":[[[1.0,1.0],[2.0,2.0],[1.0,2.0],[1.0,1.0]]],"type":"Polygon"}""", """"name":"Odd""""),
    ).joinToString(",") + """],"type":"FeatureCollection"}"""

    private val bytes = walks.encodeToByteArray()
    private val index = DocGuideFiles.index(bytes).associateBy { it.id }

    @Test fun aLineWalkStartsAtDocsPinAndKnowsItsBox() {
        val w = index.getValue("doc-walk:multi")
        assertEquals(-41.5, w.at!!.lat)
        assertEquals(172.5, w.at!!.lon)
        val box = assertNotNull(w.bounds)
        assertEquals(172.0, box.west); assertEquals(172.03, box.east); assertEquals(-41.02, box.south); assertEquals(-41.0, box.north)
    }

    @Test fun withoutAPinALineStartsAtItsFirstVertexAndAPointAtItself() {
        assertEquals(-42.0, index.getValue("doc-walk:single").at!!.lat)
        assertNotNull(index.getValue("doc-walk:single").bounds)
        val old = index.getValue("doc-walk:old")
        assertEquals(-44.0, old.at!!.lat)
        assertNull(old.bounds, "a Point walk has no line to frame")
        assertEquals(-43.0, index.getValue("doc-walk:point").at!!.lat)
    }

    @Test fun walksWithNoOrOddGeometryStillIndexWithoutAPosition() {
        assertNull(index.getValue("doc-walk:none").at)
        assertNull(index.getValue("doc-walk:polygon").at)
        assertNull(index.getValue("doc-walk:polygon").bounds)
    }

    @Test fun linesReadOnDemandPieceByPiece() {
        val multi = DocGuideFiles.line(bytes.copyOfRange(index.getValue("doc-walk:multi").start, index.getValue("doc-walk:multi").end))
        assertEquals(listOf(2, 2), multi.map { it.size })
        assertEquals(-41.02, multi[1][1].lat, "a height in a position is ignored")
        val single = DocGuideFiles.line(bytes.copyOfRange(index.getValue("doc-walk:single").start, index.getValue("doc-walk:single").end))
        assertEquals(listOf(3), single.map { it.size })
        val point = index.getValue("doc-walk:old")
        assertTrue(DocGuideFiles.line(bytes.copyOfRange(point.start, point.end)).isEmpty())
    }

    @Test fun theNewWalkFactsRead() {
        val e = DocGuideFiles.entry(bytes, index.getValue("doc-walk:multi"))
        assertEquals("800 m", e.distance)
        assertTrue(e.wheelchairs)
        assertEquals("1 hr", e.mtbTime)
        assertEquals("Advanced", e.mtbDifficulty)
        val plain = DocGuideFiles.entry(bytes, index.getValue("doc-walk:single"))
        assertNull(plain.distance)
        assertFalse(plain.wheelchairs)
        assertNull(plain.mtbTime)
    }

    @Test fun walkAlertsCarryWhenTheyWereFetched() {
        val alerts = """{"features":[{"geometry":null,"id":"doc-walk:multi","properties":{"alerts":[{"blocks":[["p","Closed."]],""" +
            """"date":"1 November 2026","heading":"Track closed"}],"fetchedAt":"2026-11-26T06:14:47Z","kind":"walk","name":"Multi"},"type":"Feature"}]}"""
        val a = DocAlertFiles.release(alerts.encodeToByteArray()).getValue("doc-walk:multi")
        assertEquals("2026-11-26T06:14:47Z", a.fetchedAt)
        assertEquals("Track closed", a.alerts.single().heading)
    }
}
