package nz.bushline.app.doc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.download.sha256
import nz.bushline.app.tileapi.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()
    private val root: File = Files.createTempDirectory("doc-repo").toFile()
    private val offline = DownloadTransport { _, _ -> throw java.io.IOException("offline") }
    private val demoFile = File(root, "demo.geojson").apply { writeText("{}") }
    private val demo = DocSnapshot(emptyList(), emptyList(), emptyList(), demoFile, demoFile, null, "fixture-1", null, "DOC", demo = true)
    private fun transport(fake: FakeRelease) = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(20_000) { block() } }

    private fun repo(transport: DownloadTransport, releases: MutableStateFlow<VerifiedRelease?>) =
        DocRepository(scope, Dispatchers.IO, releases, DatasetStore(transport, File(root, "datasets")), flowOf(demo)).also { it.start() }

    @Test fun demoOnlyWithoutAnyNationalSnapshot() {
        val r = repo(offline, MutableStateFlow(null))
        assertSame(demo, wait { r.snapshot.first { it != null } })
    }

    @Test fun nationalSnapshotReplacesTheDemoAndSurvivesAnOfflineRestart() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val release = MetadataClient(transport(fake), File(root, "metadata")).refresh()
        val s = wait { repo(transport(fake), MutableStateFlow(release)).snapshot.first { it?.demo == false } }!!
        assertEquals(sha256(fake.paths.getValue(FakeDatasets.DESCRIPTOR)), s.revision)
        assertEquals("2026-11-03", s.snapshotDate)
        assertEquals(FakeDatasets.ATTRIBUTION, s.attribution)
        assertEquals(listOf("National track"), s.tracks.map { it.name })
        assertEquals(listOf("National hut"), s.huts.map { it.name })
        assertEquals(listOf("National campsite"), s.campsites.map { it.name })
        assertEquals(FakeDatasets.tracks, s.tracksFile.readText())
        assertEquals(FakeDatasets.campsites, s.campsitesFile!!.readText())

        val first = wait { repo(offline, MutableStateFlow(null)).snapshot.first { it != null } }!!
        assertFalse("a stored national snapshot is shown without flashing the demo", first.demo)
        assertEquals(s.revision, first.revision)
    }

    @Test fun aFailedUpdateKeepsTheLastStoredSnapshotAndRetries() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val releases = MutableStateFlow<VerifiedRelease?>(MetadataClient(transport(fake), File(root, "m1")).refresh())
        val r = repo(transport(fake), releases)
        val old = wait { r.snapshot.first { it?.demo == false } }!!
        val updated = FakeDatasets.all + ("tracks" to FakeDatasets.tracks.replace("National track", "Renamed track"))
        val record = FakeDatasets.publish(updated, fake.paths)
        val pointer = fake.paths.getValue("/v1/release").decodeToString()
        fake.paths["/v1/release"] = pointer.replace(Regex(""""datasets":\[.*]}$"""), """"datasets":[$record]}""").toByteArray()
        val next = MetadataClient(transport(fake), File(root, "m2")).refresh()
        val revision = next.datasets.single().dataset.revision
        assertNotEquals(old.revision, revision)
        fake.corruptPath = next.datasets.single().dataset.file("tracks")!!.url
        releases.value = next
        wait { delay(500) }
        assertEquals("a failed download keeps the stored snapshot", old.revision, r.snapshot.value!!.revision)
        fake.corruptPath = null
        releases.value = MetadataClient(transport(fake), File(root, "m2")).refresh()
        val renamed = wait { r.snapshot.first { it?.revision == revision } }!!
        assertEquals(listOf("Renamed track"), renamed.tracks.map { it.name })
    }

    @Test fun anUnusableUpdateNeverReplacesTheStoredSnapshot() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val releases = MutableStateFlow<VerifiedRelease?>(MetadataClient(transport(fake), File(root, "m1")).refresh())
        val old = wait { repo(transport(fake), releases).snapshot.first { it?.demo == false } }!!
        val record = FakeDatasets.publish(FakeDatasets.all - "huts", fake.paths)
        val pointer = fake.paths.getValue("/v1/release").decodeToString()
        fake.paths["/v1/release"] = pointer.replace(Regex(""""datasets":\[.*]}$"""), """"datasets":[$record]}""").toByteArray()
        releases.value = MetadataClient(transport(fake), File(root, "m2")).refresh()
        wait { delay(500) }
        assertEquals(old.revision, DatasetStore(offline, File(root, "datasets")).installed(DocRepository.DATASET)!!.dataset.revision)
        val restarted = wait { repo(offline, MutableStateFlow(null)).snapshot.first { it != null } }!!
        assertEquals("the last working snapshot survives a restart", old.revision, restarted.revision)
    }

    /** Opt-in: BUSHLINE_TEST_ORIGIN serving a release with the national DOC dataset. */
    @Test fun nationalSnapshotFromALiveServer() {
        val origin = System.getenv("BUSHLINE_TEST_ORIGIN") ?: return
        val http = OriginHttpTransport(origin, true, readTimeoutMs = 60_000)
        val release = MetadataClient(http, File(root, "metadata")).refresh()
        val s = wait { repo(http, MutableStateFlow(release)).snapshot.first { it?.demo == false } }!!
        val installed = DatasetStore(offline, File(root, "datasets")).installed(DocRepository.DATASET)!!
        val start = System.nanoTime()
        DocRepository.snapshot(installed)
        val ms = (System.nanoTime() - start) / 1e6
        println("${release.release.id}: DOC ${s.snapshotDate} revision ${s.revision.take(12)}: ${s.tracks.size} tracks, " +
            "${s.huts.size} huts, ${s.campsites.size} campsites; reload and parse from disk ${"%.0f".format(ms)} ms; ${s.attribution}")
        assertTrue(s.tracks.isNotEmpty() && s.huts.isNotEmpty() && s.campsites.isNotEmpty())
    }
}
