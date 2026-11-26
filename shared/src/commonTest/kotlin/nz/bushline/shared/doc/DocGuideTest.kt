package nz.bushline.shared.doc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DocGuideTest {
    private val sha = "e1c86bbfce9e9409b7e2100de6a510ff7f1cb252e191ba5ffd8101f60c2560f4"

    // Written as the build writes it (sorted keys, compact), with one feature of each kind.
    private val huts = """{"features":[""" +
        """{"geometry":{"coordinates":[173.017574,-40.865264],"type":"Point"},"id":"doc:ABTASCOT-HS01-HT01","properties":{""" +
        """"bookable":true,"bunks":26,"category":"Great Walk","details":[{"label":"Bookings","lines":["Bookings required"]}],""" +
        """"facilities":["Heating","Toilets - flush"],"intro":"A 26-bunk hut on the \"Coast Track\".","kind":"hut","name":"Awaroa Hut",""" +
        """"photos":[{"alt":"Bunkroom","attribution":"DOC · CC BY 4.0","licence":"CC-BY-4.0","licenceUrl":"https://creativecommons.org/licenses/by/4.0/",""" +
        """"licensor":"Department of Conservation Te Papa Atawhai","source":"https://www.doc.govt.nz/awaroa/","title":"Bunkroom in Awaroa Hut",""" +
        """"variants":[{"bytes":6162,"h":209,"name":"thumb","url":"/v1/o/$sha.avif","w":320},""" +
        """{"bytes":26285,"h":783,"name":"full","url":"/v1/o/3b5bebc9106ef30075555affcb2133ac3d59dc959fedf4642f2aaad87f10ac96.avif","w":1200}]}],""" +
        """"roadEnd":"1-3 hours","sections":[{"blocks":[["h","Fees"],["p","Per person, per night."],["li","1 October – 30 April · ${'$'}55"],["x","Kept"]],""" +
        """"title":"Fees and bookings","volatile":true},{"blocks":[],"title":"Empty"},{"blocks":[["p","Take a stove."]],"title":"About this hut"}],""" +
        """"url":"https://www.doc.govt.nz/awaroa/"},"type":"Feature"},""" +
        """{"geometry":{"coordinates":[173.0,-40.8],"type":"Point"},"id":"doc:SECOND","properties":{"kind":"hut","name":"Second Hut"},"type":"Feature"}""" +
        """],"type":"FeatureCollection"}"""

    private val walks = """{"features":[{"geometry":{"coordinates":[171.301451,-43.627183],"type":"Point"},"id":"doc-walk:00b8","properties":{""" +
        """"details":[{"label":"Distance","lines":["1 km"]},{"label":"Dog access","lines":["No dogs."]}],"difficulty":"Easy",""" +
        """"intro":"Enjoy a short walk.","kind":"walk","name":"Mount Somers Nature Walk","time":"30 min one way"},"type":"Feature"},""" +
        """{"geometry":{"coordinates":[[171.0,-43.0],[171.1,-43.1]],"type":"LineString"},"id":"doc-walk:line","properties":{"name":"A line"},"type":"Feature"}""" +
        """],"type":"FeatureCollection"}"""

    private val alerts = """{"features":[{"geometry":null,"id":"doc:ABTASCOT-HS03-HT03","properties":{"alerts":[""" +
        """{"blocks":[["p","Track maintenance is underway."]],"date":"2 November 2026","heading":"Track maintenance"},""" +
        """{"blocks":[["p","No heating."]],"date":"23 October 2026","heading":"Bark Bay Hut no heating"}],"kind":"hut","name":"Bark Bay Hut"},"type":"Feature"},""" +
        """{"geometry":null,"id":"doc:NONE","properties":{"alerts":[],"name":"Quiet"},"type":"Feature"}],"type":"FeatureCollection"}"""

    @Test fun indexesEachFeatureByItsBytes() {
        val bytes = huts.encodeToByteArray()
        val index = DocGuideFiles.index(bytes)
        assertEquals(listOf("doc:ABTASCOT-HS01-HT01", "doc:SECOND"), index.map { it.id })
        assertEquals(-40.865264, index[0].at!!.lat)
        assertEquals(173.017574, index[0].at!!.lon)
        // Each range holds exactly one feature object.
        index.forEach { assertEquals('{', bytes[it.start].toInt().toChar()); assertEquals('}', bytes[it.end - 1].toInt().toChar()) }
        assertEquals("Second Hut", DocGuideFiles.entry(bytes, index[1]).name)
        assertEquals(26, index[0].bunks)
        assertNull(index[1].bunks)
    }

    @Test fun readsAHutAsDocWroteIt() {
        val bytes = huts.encodeToByteArray()
        val e = DocGuideFiles.entry(bytes, DocGuideFiles.index(bytes).first())
        assertEquals("doc:ABTASCOT-HS01-HT01", e.id)
        assertEquals("A 26-bunk hut on the \"Coast Track\".", e.intro)
        assertEquals(true, e.bookable)
        assertEquals("Great Walk", e.category)
        assertEquals("1-3 hours", e.roadEnd)
        assertEquals(listOf("Heating", "Toilets - flush"), e.facilities)
        assertEquals(listOf("Bookings required"), e.detail("bookings"))
        assertEquals("https://www.doc.govt.nz/awaroa/", e.url)
    }

    @Test fun sectionsKeepTheirBlocksAndDropEmptyOnes() {
        val bytes = huts.encodeToByteArray()
        val e = DocGuideFiles.entry(bytes, DocGuideFiles.index(bytes).first())
        assertEquals(listOf("Fees and bookings", "About this hut"), e.sections.map { it.title })
        val fees = e.sections.first()
        assertTrue(fees.volatile)
        assertEquals(false, e.sections[1].volatile)
        assertEquals(listOf(GuideBlock.Kind.Heading, GuideBlock.Kind.Paragraph, GuideBlock.Kind.Item, GuideBlock.Kind.Paragraph), fees.blocks.map { it.kind })
        assertEquals("1 October – 30 April · $55", fees.blocks[2].text)
        assertEquals("Kept", fees.blocks[3].text, "an unknown block kind keeps DOC's text as a paragraph")
    }

    @Test fun photosCarryTheirCreditAndBothSizes() {
        val bytes = huts.encodeToByteArray()
        val p = DocGuideFiles.entry(bytes, DocGuideFiles.index(bytes).first()).photos.single()
        assertEquals("DOC · CC BY 4.0", p.attribution)
        assertEquals("Department of Conservation Te Papa Atawhai", p.licensor)
        assertNull(p.credit)
        assertEquals(320, p.thumb!!.w)
        assertEquals(sha, p.thumb!!.sha256)
        assertEquals(1200, p.full!!.w)
        assertEquals(783, p.full!!.h)
    }

    @Test fun walksOfTheFirstGuideArePointsAtTheirStart() {
        val bytes = walks.encodeToByteArray()
        val index = DocGuideFiles.index(bytes)
        assertEquals(2, index.size)
        val w = index[0]
        assertEquals("Mount Somers Nature Walk", w.name)
        assertEquals("Easy", w.difficulty)
        assertEquals("30 min one way", w.time)
        assertEquals(-43.627183, w.at!!.lat)
        assertEquals(-43.0, index[1].at!!.lat, "a line with no pin starts at its first vertex")
        val e = DocGuideFiles.entry(bytes, w)
        assertEquals("walk", e.kind)
        assertEquals(listOf("1 km"), e.detail("Distance"))
        assertEquals(listOf("No dogs."), e.detail("Dog access"))
    }

    @Test fun alertsByIdSkipFeaturesWithNone() {
        val a = DocAlertFiles.release(alerts.encodeToByteArray())
        assertEquals(setOf("doc:ABTASCOT-HS03-HT03"), a.keys)
        assertNull(a.getValue("doc:ABTASCOT-HS03-HT03").fetchedAt, "guides before 2026-11-26 carry no fetch time")
        val list = a.getValue("doc:ABTASCOT-HS03-HT03").alerts
        assertEquals(listOf("Track maintenance", "Bark Bay Hut no heating"), list.map { it.heading })
        assertEquals("2 November 2026", list[0].date)
        assertEquals("Track maintenance is underway.", list[0].blocks.single().text)
    }

    @Test fun aShaIsOnlyReadFromAMediaUrl() {
        assertNull(GuideImage(1, 1, 1, "/v1/o/abc.avif").sha256)
        assertNull(GuideImage(1, 1, 1, "https://elsewhere/v1/o/$sha.avif").sha256)
        assertEquals(sha, GuideImage(1, 1, 1, "/v1/o/$sha.avif").sha256)
    }

    @Test fun onlyHttpsLinksAreKept() {
        val feature = """{"id":"doc:X","properties":{"name":"X","url":"http://www.doc.govt.nz/x","photos":[{"attribution":"a",""" +
            """"creditUrl":"javascript:alert(1)","licenceUrl":"https://creativecommons.org/licenses/by/4.0/","source":"intent://x",""" +
            """"variants":[{"name":"thumb","w":1,"h":1,"url":"/v1/o/$sha.avif"}]}]}}"""
        val e = DocGuideFiles.entry(feature.encodeToByteArray())
        assertNull(e.url)
        val p = e.photos.single()
        assertNull(p.creditUrl)
        assertNull(p.source)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", p.licenceUrl)
    }

    @Test fun brokenJsonFails() {
        assertFailsWith<IllegalArgumentException> { DocGuideFiles.index("""{"features":[{"id":"x"""".encodeToByteArray()) }
    }
}
