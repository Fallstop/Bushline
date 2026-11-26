package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DatasetStoreTest {
    private fun dir() = Files.createTempDirectory("datasets").toFile()
    private fun transport(fake: FakeRelease) = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
    private val offline = DownloadTransport { _, _ -> throw java.io.IOException("offline") }
    private fun doc(fake: FakeRelease, root: File = dir()) = MetadataClient(transport(fake), root).refresh().datasets.single()

    @Test fun releaseMetadataVerifiesDescriptorsAndReopensThem() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val root = dir()
        val v = doc(fake, root)
        assertEquals(listOf("tracks", "huts", "campsites"), v.dataset.files.map { it.id })
        assertEquals(FakeDatasets.ATTRIBUTION, v.dataset.attribution)
        assertEquals(v.dataset, MetadataClient(offline, root).lastVerified()!!.datasets.single().dataset)
        fake.corruptPath = FakeDatasets.DESCRIPTOR
        // Verified here already, under the same pointer: kept, and not asked for again.
        assertEquals(listOf(v.dataset), MetadataClient(transport(fake), root).refresh().datasets.map { it.dataset })
        val skipped = MetadataClient(transport(fake), dir()).refresh()
        assertEquals("a bad descriptor never blocks the layers", 3, skipped.indices.size)
        assertEquals(emptyList<VerifiedDataset>(), skipped.datasets)
        fake.corruptPath = null
        val original = fake.paths.getValue(FakeDatasets.DESCRIPTOR)
        val unreadable = original.decodeToString().replace("\"geojson\"", "\"fgb\"").toByteArray()
        fake.paths[FakeDatasets.DESCRIPTOR] = unreadable
        val pointer = fake.paths.getValue("/v1/release").decodeToString()
        fake.paths["/v1/release"] = pointer.replace("\"${v.dataset.revision}\",\"bytes\":${original.size}",
            "\"${nz.bushline.app.download.sha256(unreadable)}\",\"bytes\":${unreadable.size}").also { assertNotEquals(pointer, it) }.toByteArray()
        assertEquals(emptyList<VerifiedDataset>(), MetadataClient(transport(fake), root).refresh().datasets)
        fake.paths.remove(FakeDatasets.DESCRIPTOR)
        assertEquals(3, MetadataClient(transport(fake), root).refresh().indices.size)
    }

    @Test fun installVerifiesFilesAndSurvivesARestart() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val v = doc(fake); val root = dir()
        val installed = DatasetStore(transport(fake), root).install(v)
        assertEquals(FakeDatasets.tracks, installed.files.getValue("tracks").readText())
        assertEquals(FakeDatasets.campsites, installed.files.getValue("campsites").readText())
        val again = DatasetStore(offline, root).installed("doc")!!
        assertEquals(v.dataset.revision, again.dataset.revision)
        assertEquals(installed.files, again.files)
        val before = fake.requestedPaths().size
        DatasetStore(transport(fake), root).install(v)
        assertEquals("verified files are not fetched again", before, fake.requestedPaths().size)
        assertNull(DatasetStore(offline, dir()).installed("doc"))
    }

    @Test fun aCorruptObjectInstallsNothing() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val v = doc(fake); val root = dir()
        fake.corruptPath = v.dataset.file("huts")!!.url
        val store = DatasetStore(transport(fake), root)
        assertThrows(IllegalArgumentException::class.java) { store.install(v) }
        assertNull(store.installed("doc"))
        fake.corruptPath = null
        assertEquals(3, store.install(v).files.size)
    }

    @Test fun damagedLocalFilesAreDetectedAndHealed() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val v = doc(fake); val root = dir()
        val tracks = DatasetStore(transport(fake), root).install(v).files.getValue("tracks")
        tracks.writeText(FakeDatasets.tracks.replace("National", "Altered"))
        assertThrows(IllegalArgumentException::class.java) { DatasetStore(offline, root).installed("doc") }
        assertEquals(FakeDatasets.tracks, DatasetStore(transport(fake), root).install(v).files.getValue("tracks").readText())
    }

    @Test fun pruneKeepsOnlyInstalledFiles() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val v = doc(fake); val root = dir()
        val store = DatasetStore(transport(fake), root)
        val live = store.install(v).files.values.toSet()
        val stale = File(root, "files/${"0".repeat(64)}.geojson").apply { writeText("{}") }
        val partial = File(root, "files/${"1".repeat(64)}.geojson~part").apply { writeText("{") }
        store.prune()
        assertFalse(stale.exists()); assertFalse(partial.exists())
        assertTrue(live.all { it.exists() })
    }

    @Test fun anInstallHoldsNoLockWhileItReadsAndPruneLeavesItsFiles() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val v = doc(fake); val root = dir()
        val store = DatasetStore(transport(fake), root)
        val other = java.util.concurrent.Executors.newSingleThreadExecutor()
        val kept = store.install(v) { installed ->
            // Another thread can use the store meanwhile: one dataset's slow parse never holds up another's.
            other.submit { store.prune() }.get(5, java.util.concurrent.TimeUnit.SECONDS)
            installed.files.values.all { it.exists() }
        }
        other.shutdown()
        assertTrue("files of an install still in progress are not pruned", kept)
        assertEquals(3, DatasetStore(offline, root).installed("doc")!!.files.size)
    }

    /** Opt-in end-to-end: BUSHLINE_TEST_ORIGIN serving a release with the national DOC dataset. */
    @Test fun nationalDatasetFromALiveServer() {
        val origin = System.getenv("BUSHLINE_TEST_ORIGIN") ?: return
        val http = OriginHttpTransport(origin, true, readTimeoutMs = 60_000)
        val v = MetadataClient(http, dir()).refresh().datasets.single { it.dataset.id == "doc" }
        val start = System.nanoTime()
        val installed = DatasetStore(http, dir()).install(v)
        val ms = (System.nanoTime() - start) / 1e6
        v.dataset.files.forEach { f -> assertEquals(f.content.bytes, installed.files.getValue(f.id).length()) }
        println("installed ${v.dataset.id} ${v.dataset.revision.take(12)} (${v.dataset.snapshotDate}): " +
            v.dataset.files.joinToString { "${it.id} ${it.features} features, ${it.blob.bytes} B gzip, ${it.content.bytes} B" } +
            "; download, verify and unpack ${"%.0f".format(ms)} ms")
    }
}
