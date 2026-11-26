package nz.bushline.shared.doc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The live alerts body served outside releases (live-alerts contract). */
class DocAlertsTest {
    private val feature = """{"geometry":null,"id":"doc-walk:abc","properties":{"alerts":[{"blocks":[["p","Closed for maintenance."]],""" +
        """"date":"1 December 2026","heading":"Track closed","links":[{"text":"Operation map","url":"https://www.doc.govt.nz/map.pdf"},""" +
        """{"text":"Not https","url":"http://example.com/x"},{"url":"https://maps.arcgis.com/a"},{"text":"Script","url":"javascript:alert(1)"}]}],""" +
        """"kind":"walk","name":"A walk"},"type":"Feature"}"""

    private fun body(schema: String = "1", dataset: String = "\"doc-guide\"", checkedAt: String = "\"2026-11-27T16:05:12Z\"") =
        """{"attribution":"DOC alerts: © Crown copyright","checkedAt":$checkedAt,"dataset":$dataset,""" +
            """"features":[$feature],"fetchedAt":{"huts":"2026-11-27T16:05:00Z"},"schemaVersion":$schema}"""

    @Test fun aLiveBodyReadsItsCheckAndFeatures() {
        val live = DocAlertFiles.live(body().encodeToByteArray())
        assertEquals("2026-11-27T16:05:12Z", live.checkedAt)
        assertEquals("DOC alerts: © Crown copyright", live.attribution)
        val alert = live.byId.getValue("doc-walk:abc").alerts.single()
        assertEquals("Track closed", alert.heading)
        assertEquals("Closed for maintenance.", alert.blocks.single().text)
    }

    @Test fun onlyHttpsLinksAreKeptAndAMissingTextIsTheAddress() {
        val links = DocAlertFiles.live(body().encodeToByteArray()).byId.getValue("doc-walk:abc").alerts.single().links
        assertEquals(listOf(GuideLink("Operation map", "https://www.doc.govt.nz/map.pdf"),
            GuideLink("https://maps.arcgis.com/a", "https://maps.arcgis.com/a")), links)
    }

    @Test fun anotherSchemaDatasetOrNoCheckIsRefused() {
        assertFailsWith<IllegalArgumentException> { DocAlertFiles.live(body(schema = "2").encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { DocAlertFiles.live(body(dataset = "\"doc\"").encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { DocAlertFiles.live(body(checkedAt = "null").encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { DocAlertFiles.live(body(checkedAt = "\"yesterday\"").encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { DocAlertFiles.live("""{"schemaVersion":1,"dataset":"doc-guide"""".encodeToByteArray()) }
    }

    @Test fun anEmptyLiveListMeansNoCurrentAlerts() {
        val live = DocAlertFiles.live(body().replace("[$feature]", "[]").encodeToByteArray())
        assertTrue(live.byId.isEmpty())
    }

    @Test fun aReleaseFileReadsTheSameFeatures() {
        val release = DocAlertFiles.release("""{"features":[$feature],"type":"FeatureCollection"}""".encodeToByteArray())
        assertEquals(2, release.getValue("doc-walk:abc").alerts.single().links.size)
    }
}
