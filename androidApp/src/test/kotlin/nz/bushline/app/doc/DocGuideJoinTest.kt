package nz.bushline.app.doc

import nz.bushline.app.download.sha256
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.tracksOf
import nz.bushline.app.shell.walksNamed
import nz.bushline.app.shell.walksOn
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideImage
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.LatLon
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class DocGuideJoinTest {
    private val root: File = Files.createTempDirectory("doc-guide").toFile()

    // A track running east along latitude -41 from 173.00 to 173.02 (about 1.7 km).
    private val track = DocTrack("doc:T1", "T1", "Coast Track", listOf(listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.02))), emptyMap(), null, false)
    private val hut = DocHut("doc:H1", "H1", "Bay Hut", LatLon(-41.0, 173.01), "Hut", emptyMap())

    private fun walk(id: String, name: String, lat: Double, lon: Double) = GuideRef(id, "walk", name, LatLon(lat, lon), "Easy", "1 hr", 0, 0)

    private fun file(name: String, text: String) = File(root, name).apply { writeText(text) }

    private fun feature(id: String, lon: Double, lat: Double, props: String) =
        """{"geometry":{"coordinates":[$lon,$lat],"type":"Point"},"id":"$id","properties":{$props},"type":"Feature"}"""

    @Test fun aHutOpensItsGuideRecordByTheSameId() {
        val huts = file("huts", """{"features":[${feature(hut.id, 173.01, -41.0, """"intro":"By the bay.","name":"Bay Hut"""")}]}""")
        val walks = file("walks", """{"features":[${feature("doc-walk:w1", 173.005, -41.0005, """"difficulty":"Easy","kind":"walk","name":"Bay walk"""")}]}""")
        val alerts = file("alerts", """{"features":[{"geometry":null,"id":"${hut.id}","properties":{"alerts":[{"blocks":[],"heading":"Closed"}]}}]}""")
        val g = DocGuide.read(mapOf("huts" to huts, "walks" to walks), alerts, "rev", "2026-11-24", "DOC")
        assertTrue(g.has(hut.id))
        assertEquals("By the bay.", g.entry(hut.id)!!.intro)
        assertEquals(listOf("Closed"), g.alerts(hut.id)!!.alerts.map { it.heading })
        assertNull("a hut DOC's guide does not describe keeps today's page", g.entry("doc:OTHER"))
        assertEquals(listOf("Bay walk"), g.walks.map { it.name })
        assertEquals("walk", g.entry("doc-walk:w1")!!.kind)
    }

    @Test fun aTrackListsWalksStartingOnItsLine() {
        val walks = listOf(
            walk("on", "On the line", -41.0005, 173.01), // about 55 m off the line
            walk("end", "Past the end", -41.0, 173.0215), // about 125 m past the east end
            walk("off", "Too far", -41.003, 173.01), // about 330 m off
            walk("far", "Elsewhere", -43.0, 171.0),
        )
        assertEquals(listOf("On the line", "Past the end"), walksOn(walks, track) { emptyList() }.map { it.name })
        assertTrue(walksOn(walks, track.copy(parts = emptyList())) { emptyList() }.isEmpty())
    }

    @Test fun aWalkListsTracksNearItsStartButNotHuts() {
        val doc = DocSnapshot(listOf(track), listOf(hut), emptyList(), File("t"), File("h"), null, "r", null, "DOC")
        assertEquals(listOf("doc:T1"), doc.tracksOf(walk("p", "Point walk", -41.002, 173.01), emptyList()).map { it.id })
        assertTrue("400 m away is not 'here'", doc.tracksOf(walk("p", "Point walk", -41.0036, 173.01), emptyList()).isEmpty())
    }

    @Test fun walksAreSearchedByNameNearestFirst() {
        val walks = listOf(walk("a", "Bay walk", -41.5, 173.0), walk("b", "Big bay loop", -41.01, 173.0), walk("c", "Summit", -41.0, 173.0))
        val found = walksNamed(walks, "bay", LatLon(-41.0, 173.0), 10)
        assertEquals(listOf("b", "a"), found.map { it.id })
        assertTrue(found.all { it.kind == DocKind.Walk })
        assertEquals(1, walksNamed(walks, "bay", LatLon(-41.0, 173.0), 1).size)
    }

    @Test fun photosAreKeptOnlyWhenTheyMatchTheirHash() = MockWebServer().use { server ->
        val good = "real photo bytes".toByteArray()
        val sha = sha256(good)
        server.enqueue(MockResponse().setBody(Buffer().write(good)))
        server.enqueue(MockResponse().setBody(Buffer().write("tampered".toByteArray())))
        val origin = server.url("/").toString().removeSuffix("/")
        val cache = PhotoCache(File(root, "photos"), origin, { OkHttpClient() })
        val image = GuideImage(320, 200, good.size.toLong(), "/v1/o/$sha.avif")
        assertArrayEquals(good, cache.bytes(image))
        assertArrayEquals("a second look comes from the disk", good, cache.bytes(image))
        assertEquals(1, server.requestCount)

        val other = GuideImage(320, 200, 8, "/v1/o/${"0".repeat(64)}.avif")
        val failed = runCatching { cache.bytes(other) }.exceptionOrNull()
        assertTrue(failed is IOException)
        assertFalse(File(root, "photos/${"0".repeat(64)}.avif").exists())
        assertNull("no origin, nothing cached: no photo", PhotoCache(File(root, "none"), null, { OkHttpClient() }).bytes(other))
    }

    /** Opt-in: `BUSHLINE_DOC_GUIDE_OUT=<data>/out/<date>` reads a whole built guide, every entry included. */
    @Test fun aBuiltGuideReadsWhole() {
        val out = System.getenv("BUSHLINE_DOC_GUIDE_OUT")?.let(::File)
        org.junit.Assume.assumeTrue(out?.isDirectory == true)
        val files = listOf("huts", "campsites", "walks").associateWith { File(out, "guide-$it.geojson") }
        val started = System.nanoTime()
        val g = DocGuide.read(files, File(out, "guide-alerts.geojson"), "rev", null, "DOC")
        val indexed = (System.nanoTime() - started) / 1_000_000
        val all = files.values.flatMap { f -> nz.bushline.shared.doc.DocGuideFiles.index(f.readBytes()).map { it.id } }
        val entries = all.map { g.entry(it)!! }
        println("guide: ${all.size} entries, ${g.walks.size} walks, ${entries.sumOf { it.photos.size }} photos, indexed in $indexed ms")
        assertTrue(entries.all { it.name.isNotBlank() })
        assertTrue(entries.flatMap { it.photos }.all { it.thumb?.sha256 != null && it.full?.sha256 != null && it.attribution != null })
    }

    @Test fun theDiskCacheStaysWithinItsBudget() = MockWebServer().use { server ->
        val photos = (1..3).map { ByteArray(1000) { b -> (b * it).toByte() } }
        photos.forEach { server.enqueue(MockResponse().setBody(Buffer().write(it))) }
        val dir = File(root, "small")
        val cache = PhotoCache(dir, server.url("/").toString().removeSuffix("/"), { OkHttpClient() }, diskBudget = 2500)
        photos.forEach { p ->
            cache.bytes(GuideImage(1, 1, 1000, "/v1/o/${sha256(p)}.avif"))
            File(dir, "${sha256(p)}.avif").setLastModified(System.currentTimeMillis() - 10_000 + photos.indexOf(p) * 1000L)
        }
        assertEquals(2, dir.listFiles()!!.count { it.name.endsWith(".avif") })
    }
}
