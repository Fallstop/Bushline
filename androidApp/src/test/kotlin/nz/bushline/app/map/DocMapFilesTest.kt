package nz.bushline.app.map

import nz.bushline.app.doc.DocFilesRef
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocMapFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun snapshot(revision: String): DocSnapshot {
        val tracks = temp.root.resolve("tracks-$revision.geojson").apply { writeText(
            """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:T1","geometry":{"type":"LineString","coordinates":[[173.05,-40.96],[173.06,-40.96]]},"properties":{"assetId":"T1","name":"Test Track"}}]}""") }
        val huts = temp.root.resolve("huts-$revision.geojson").apply { writeText("""{"type":"FeatureCollection","features":[]}""") }
        return DocSnapshot(DocFeatures.parseTracks(tracks.readText()), emptyList(), emptyList(), tracks, huts, null, revision, null, "DOC")
    }

    @Test fun existingCopiesAreFoundByRevisionWithoutTheParsedSnapshot() {
        val root = temp.newFolder("doc-map")
        val doc = snapshot("r1")
        assertNull("nothing is drawn from copies that were never written", DocMapFiles.existing(DocFilesRef("r1", doc.tracksFile), root))
        val written = DocMapFiles.prepare(doc, root)
        assertEquals(written, DocMapFiles.existing(DocFilesRef("r1", doc.tracksFile), root))
        assertTrue(written.getValue(DocMapFiles.TRACKS).readText().contains("\"assetId\":\"T1\""))
        assertNull("another revision's copies are never used", DocMapFiles.existing(DocFilesRef("r2", doc.tracksFile), root))
    }

    @Test fun aCopyTheSystemClearedIsWrittenAgainDespiteItsMarker() {
        val root = temp.newFolder("doc-map")
        val doc = snapshot("r1")
        val tracks = DocMapFiles.prepare(doc, root).getValue(DocMapFiles.TRACKS)
        tracks.delete()
        assertNull("a copy missing its data is not drawn", DocMapFiles.existing(DocFilesRef("r1", doc.tracksFile), root))
        assertEquals(tracks, DocMapFiles.prepare(doc, root).getValue(DocMapFiles.TRACKS))
        assertTrue(tracks.isFile)
    }
}
