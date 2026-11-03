package nz.bushline.app.shell

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.DocMapFiles
import nz.bushline.app.panels.placeName
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocQueriesTest {
    // A track running east along -41.0 and a hut about 350 m north of a point 200 m from the track.
    private val doc = DocSnapshot(
        DocFeatures.parseTracks("""{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:T","geometry":{"type":"LineString",
            "coordinates":[[173.0,-41.0],[173.1,-41.0]]},"properties":{"assetId":"T","name":"Ridge Track"}}]}"""),
        DocFeatures.parseHuts("""{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H","geometry":{"type":"Point",
            "coordinates":[173.05,-40.995]},"properties":{"assetId":"H","name":"Ridge Hut"}}]}"""),
        emptyList(), File("t"), File("h"), null, "rev", null, "DOC", demo = false,
    )

    @Test fun aPinNearAHutIsNamedForItEvenWhenATrackIsCloser() {
        val at = LatLon(-40.9982, 173.05)
        assertEquals("Near Ridge Hut", placeName(at, doc))
        assertEquals("On Ridge Track", placeName(LatLon(-41.0005, 173.02), doc))
    }

    @Test fun nearestFirstWithBearingsToTheNearestVertex() {
        val near = doc.near(LatLon(-41.001, 173.05), 1_000.0, 5)
        assertEquals(listOf(DocKind.Track, DocKind.Hut), near.map { it.kind })
        assertEquals("Ridge Track", near.first().name)
        assertTrue(doc.near(LatLon(-41.5, 173.05), 1_000.0, 5).isEmpty())
    }

    @Test fun legsNameTheirTracksWithoutTheGraph() {
        assertEquals("Ridge Track", PlanMath.along(listOf("doc:T#0", "doc:T#1"), doc))
        assertEquals("tracks", PlanMath.along(listOf("doc:gone#0"), doc))
    }

    @Test fun snapCandidatesAreTheLinesNearThePointAndLegsAreCached() {
        val graph = PlanMath.graph(doc)!!
        assertEquals(1, PlanLegs.candidates(graph, LatLon(-41.0002, 173.05)).size)
        assertTrue(PlanLegs.candidates(graph, LatLon(-41.01, 173.05)).isEmpty())
        val plan = PlanDraft(points = listOf(LatLon(-41.0, 173.01), LatLon(-41.0, 173.09)))
        assertEquals(nz.bushline.shared.plan.LegMode.STRAIGHT, PlanLegs.known(plan, graph).single().mode)
        val legs = PlanLegs.legs(plan, graph)
        assertEquals(nz.bushline.shared.plan.LegMode.FOLLOWS_LINE, legs.single().mode)
        assertTrue(PlanLegs.known(plan, graph).single() === legs.single())
    }

    @Test fun slimCopiesAreTrustedOnlyOnceMarkedComplete() {
        val root = Files.createTempDirectory("docmap").toFile()
        val files = DocMapFiles.prepare(doc, root)
        val tracks = files.getValue(DocMapFiles.TRACKS)
        tracks.writeText("garbage")
        File(tracks.parentFile, "complete").delete()
        DocMapFiles.prepare(doc, root)
        assertTrue("rewritten after an unfinished copy", tracks.readText().startsWith("""{"type":"FeatureCollection""""))
    }
}
