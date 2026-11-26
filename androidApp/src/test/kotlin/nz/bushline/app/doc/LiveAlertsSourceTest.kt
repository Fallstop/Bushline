package nz.bushline.app.doc

import nz.bushline.app.doc.LiveAlertsSource.Outcome
import nz.bushline.shared.doc.DocAlertFiles
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LiveAlertsSourceTest {
    private val root: File = Files.createTempDirectory("live-alerts").toFile()
    private val dir = File(root, "tile-api/live")
    private var now = 1_000_000L

    private fun body(checkedAt: String, heading: String = "Track closed") =
        """{"schemaVersion":1,"dataset":"doc-guide","checkedAt":"$checkedAt","features":[{"geometry":null,"id":"doc:H1",""" +
            """"properties":{"alerts":[{"blocks":[["p","Closed."]],"heading":"$heading"}],"kind":"hut","name":"Hut"}}]}"""

    private fun source(server: MockWebServer?) =
        LiveAlertsSource(dir, server?.url("/")?.toString()?.removeSuffix("/"), { OkHttpClient() }, clock = { now })

    @Test fun aFetchedCopyIsShownKeptAndAskedAfterWithItsTag() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody(body("2026-11-27T16:05:12Z")).setHeader("ETag", "\"sha256-aa\""))
        server.enqueue(MockResponse().setResponseCode(304))
        val s = source(server)
        assertEquals(Outcome.Updated, s.refresh())
        assertEquals("2026-11-27T16:05:12Z", s.alerts.value!!.checkedAt)
        assertEquals("/v1/live/doc-alerts.json", server.takeRequest().path)
        assertTrue(File(dir, "doc-alerts.json").isFile)

        assertEquals("asked again within 15 minutes", Outcome.Skipped, s.refresh())
        now += LiveAlertsSource.EVERY_MILLIS
        assertEquals(Outcome.Unchanged, s.refresh())
        assertEquals("\"sha256-aa\"", server.takeRequest().getHeader("If-None-Match"))
        assertEquals("a 304 keeps what is shown", "Track closed", s.alerts.value!!.byId.getValue("doc:H1").alerts.single().heading)
        assertEquals(2, server.requestCount)
    }

    @Test fun aServerWithoutTheRouteLeavesTheReleaseAlerts() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setResponseCode(404))
        val s = source(server)
        assertEquals(Outcome.Absent, s.refresh())
        assertNull(s.alerts.value)
        assertFalse(File(dir, "doc-alerts.json").exists())
    }

    @Test fun aBadBodyOrAFailureNeverReplacesTheKeptCopy() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody(body("2026-11-27T16:05:12Z")))
        server.enqueue(MockResponse().setBody("""{"schemaVersion":2,"dataset":"doc-guide"}"""))
        server.enqueue(MockResponse().setResponseCode(503))
        val s = source(server)
        assertEquals(Outcome.Updated, s.refresh())
        val kept = File(dir, "doc-alerts.json").readBytes()
        now += LiveAlertsSource.EVERY_MILLIS
        assertEquals(Outcome.Failed, s.refresh())
        assertEquals("a bad body is an answer: not asked again at once", Outcome.Skipped, s.refresh())
        now += LiveAlertsSource.EVERY_MILLIS
        assertEquals(Outcome.Failed, s.refresh())
        assertEquals("a 503 is an answer too", Outcome.Skipped, s.refresh())
        assertEquals(3, server.requestCount)
        assertEquals("2026-11-27T16:05:12Z", s.alerts.value!!.checkedAt)
        assertTrue(kept.contentEquals(File(dir, "doc-alerts.json").readBytes()))
    }

    @Test fun theKeptCopyServesARestartOffline() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody(body("2026-11-27T16:05:12Z")).setHeader("ETag", "\"sha256-bb\""))
        source(server).refresh()
        server.shutdown()
        val restarted = source(server)
        restarted.loadKept()
        assertEquals("2026-11-27T16:05:12Z", restarted.alerts.value!!.checkedAt)
        assertEquals("offline", Outcome.Failed, restarted.refresh())
        assertEquals("a network failure is no answer, so the network's return asks again", Outcome.Failed, restarted.refresh())
        assertEquals("2026-11-27T16:05:12Z", restarted.alerts.value!!.checkedAt)
    }

    @Test fun anUnreadableKeptCopyIsIgnored() {
        dir.mkdirs()
        File(dir, "doc-alerts.json").writeText("{not json")
        val s = source(null)
        s.loadKept()
        assertNull(s.alerts.value)
        assertEquals("no origin, nothing to ask", Outcome.Skipped, s.refresh())
    }

    private fun guide(asOf: String?) = DocGuide(emptyMap(), emptyList(), DocAlertFiles.release(
        """{"features":[{"id":"doc:H1","properties":{"alerts":[{"heading":"From the release"}]}}]}""".encodeToByteArray()),
        "r", "2026-11-24", "DOC", asOf)

    @Test fun theMoreRecentlyCheckedAlertsWin() {
        val live = DocAlertFiles.live(body("2026-11-27T16:05:12Z", heading = "Live").encodeToByteArray())
        val newer = LiveAlertsSource.preferred(guide("2026-11-26T06:14:47Z"), live)
        assertEquals("Live", newer.alerts("doc:H1")!!.alerts.single().heading)
        assertEquals("2026-11-27T16:05:12Z", newer.alertsAsOf)

        val release = guide("2026-11-28T00:00:00Z")
        assertSame("a release checked later keeps its own alerts", release, LiveAlertsSource.preferred(release, live))
        val noLive = guide(null)
        assertSame(noLive, LiveAlertsSource.preferred(noLive, null))
        assertEquals("without acquiredAt or fetchedAt the release is as of its snapshot", "2026-11-24", noLive.alertsAsOf)
        assertEquals("a snapshot date is older than a live check", "2026-11-27T16:05:12Z", LiveAlertsSource.preferred(noLive, live).alertsAsOf)
    }
}
