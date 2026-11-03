package nz.bushline.app.tileapi

import nz.bushline.app.download.OriginHttpTransport
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import nz.bushline.app.legacy.MetadataClient as LegacyMetadataClient

/** App builds from before datasets must keep verifying releases that carry them. */
class DatasetCompatibilityTest {
    private fun dir() = Files.createTempDirectory("dataset-compat").toFile()
    private fun transport(fake: FakeRelease) = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)

    @Test fun preDatasetClientVerifiesAReleaseWithDatasets() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        assertTrue(fake.paths.getValue("/v1/release").decodeToString().contains("\"datasets\""))
        val root = dir()
        val legacy = LegacyMetadataClient(transport(fake), root).refresh()
        assertEquals("r1", legacy.release.id)
        assertEquals(listOf("aerial", "topo50", "osm"), legacy.indices.map { it.layer.id })
        assertEquals(3, LegacyMetadataClient(transport(fake), root).lastVerified()!!.indices.size)
        assertFalse("old clients never fetch datasets", fake.requestedPaths().any { "datasets" in it || it.endsWith(".geojson.gz") })
    }

    @Test fun snapshotsMoveBetweenOldAndNewBuilds() = FakeRelease(doc = FakeDatasets.all).use { fake ->
        val upgraded = dir()
        LegacyMetadataClient(transport(fake), upgraded).refresh()
        val reopened = MetadataClient(transport(fake), upgraded).lastVerified()!!
        assertEquals("r1", reopened.release.id)
        assertEquals("descriptors arrive with the next refresh", emptyList<VerifiedDataset>(), reopened.datasets)
        assertEquals(listOf("doc"), MetadataClient(transport(fake), upgraded).refresh().datasets.map { it.dataset.id })
        val downgraded = dir()
        MetadataClient(transport(fake), downgraded).refresh()
        assertEquals("r1", LegacyMetadataClient(transport(fake), downgraded).lastVerified()!!.release.id)
    }

    /** Opt-in: BUSHLINE_TEST_ORIGIN=http://127.0.0.1:<port> serving a scratch store with datasets. */
    @Test fun preDatasetClientVerifiesALiveServer() {
        val origin = System.getenv("BUSHLINE_TEST_ORIGIN") ?: return
        val legacy = LegacyMetadataClient(OriginHttpTransport(origin, true), dir()).refresh()
        val current = MetadataClient(OriginHttpTransport(origin, true), File(dir(), "m")).refresh()
        assertEquals(current.release.id, legacy.release.id)
        assertEquals(current.indices.map { it.layer.id }, legacy.indices.map { it.layer.id })
        assertTrue(current.datasets.isNotEmpty())
        println("legacy client verified ${legacy.release.id}: ${legacy.indices.size} layers; current client also sees ${current.datasets.map { it.dataset.id }}")
    }
}
