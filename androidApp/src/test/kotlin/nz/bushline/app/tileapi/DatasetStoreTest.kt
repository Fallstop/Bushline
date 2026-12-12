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

    @Test fun packedInstallsReopenHealAndRespectExistingRawCopies() {
        val tracks = FakeDatasets.tracks + " ".repeat(90_000)
        FakeRelease(doc = FakeDatasets.all + ("tracks" to tracks)).use { fake ->
            val v = doc(fake)
            val root = dir()
            val store = DatasetStore(transport(fake), root)
            val path = store.install(v) { pending ->
                store.prune()
                assertArrayEquals(tracks.encodeToByteArray(), pending.read("tracks"))
                pending.files.getValue("tracks")
            }
            assertTrue(path.length() < 4096)
            val stale = File(path.parentFile, "old.bsz").apply { writeBytes(path.readBytes()) }
            store.prune()
            assertFalse(stale.exists())
            assertArrayEquals(tracks.encodeToByteArray(), DatasetStore(offline, root).installed("doc")!!.read("tracks"))
            path.writeBytes(path.readBytes().copyOf(256))
            assertThrows(IllegalArgumentException::class.java) { DatasetStore(offline, root).installed("doc") }
            val prior = fake.requestedPaths().size
            assertArrayEquals(tracks.encodeToByteArray(), store.install(v).read("tracks"))
            assertEquals(prior + 1, fake.requestedPaths().size)
            val legacy = File(root, "files/${v.dataset.file("tracks")!!.content.sha256}.geojson")
            legacy.writeText(tracks)
            assertTrue(path.delete())
            val older = DatasetStore(offline, root)
            assertEquals(legacy, older.installed("doc")!!.files["tracks"])
            assertEquals(legacy, older.install(v).files["tracks"])
            assertEquals(tracks, legacy.readText())
        }
    }

    @Test fun wholeFilesKeepTheOriginalObjectAndReverifyBeforeReuse() {
        val tracks = FakeDatasets.tracks + " ".repeat(90_000)
        FakeRelease(doc = FakeDatasets.all + ("tracks" to tracks)).use { fake ->
            val v = doc(fake)
            val f = v.dataset.file("tracks")!!
            val root = dir()
            val store = DatasetStore(transport(fake), root)
            val whole = store.install(v, wholeFiles = true) { it }
            val path = whole.files.getValue("tracks")
            store.prune()
            assertArrayEquals(fake.paths[f.url], path.readBytes())
            val reopened = DatasetStore(offline, root).installed("doc")!!
            assertEquals(tracks, reopened.read("tracks").decodeToString())
            path.writeBytes(path.readBytes().apply { this[10] = (this[10] + 1).toByte() })
            assertThrows(IllegalArgumentException::class.java) { store.installed("doc") }
            assertEquals(tracks, store.install(v, wholeFiles = true) { it.read("tracks").decodeToString() })
            val invalid = f.copy(content = f.content.copy(sha256 = "f".repeat(64)))
            val wrong = VerifiedDataset(v.dataset.copy(files = listOf(invalid)), v.descriptor)
            assertThrows(IllegalArgumentException::class.java) { store.install(wrong, wholeFiles = true) { fail("unverified input") } }
            assertEquals(tracks, store.installed("doc")!!.read("tracks").decodeToString())
        }
    }

    /** Opt-in end-to-end: BUSHLINE_TEST_ORIGIN serving a release with the national DOC dataset. */
    @Test fun nationalDatasetFromALiveServer() {
        val origin = System.getenv("BUSHLINE_TEST_ORIGIN") ?: return
        val http = OriginHttpTransport(origin, true, readTimeoutMs = 60_000)
        val v = MetadataClient(http, dir()).refresh().datasets.single { it.dataset.id == "doc" }
        val start = System.nanoTime()
        val installed = DatasetStore(http, dir()).install(v)
        val ms = (System.nanoTime() - start) / 1e6
        v.dataset.files.forEach { f -> assertEquals(f.content.bytes, installed.read(f.id).size.toLong()) }
        println("installed ${v.dataset.id} ${v.dataset.revision.take(12)} (${v.dataset.snapshotDate}): " +
            v.dataset.files.joinToString { "${it.id} ${it.features} features, ${it.blob.bytes} B gzip, ${it.content.bytes} B" } +
            "; download, verify and unpack ${"%.0f".format(ms)} ms")
    }
}
