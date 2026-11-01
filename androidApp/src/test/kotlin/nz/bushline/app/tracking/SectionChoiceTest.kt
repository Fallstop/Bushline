package nz.bushline.app.tracking

import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.SectionProgress
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.TrackSection
import nz.bushline.shared.tracking.TravelDirection
import org.junit.Assert.*
import org.junit.Test

class SectionChoiceTest {
    // Two parts of one DOC record that do not touch: they must never be joined.
    private val track = DocFeatures.parseTracks("""{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:M","geometry":
        {"type":"MultiLineString","coordinates":[[[173.0,-41.0],[173.01,-41.0]],[[173.03,-41.0],[173.03,-40.99,12.5]]]},
        "properties":{"assetId":"M","name":"Multi","clipped":true}}]}""").single()

    @Test fun eachSectionIsExactlyOneSourcePartWithItsIdentity() {
        val second = SectionChoice.definition(track, "rev-7", SectionDraft(track.id, partIndex = 1))
        assertEquals("doc:M", second.routeId)
        assertEquals("rev-7", second.revision)
        assertEquals("part-2", second.partId)
        assertEquals(2, second.vertices.size)
        assertEquals(173.03, second.vertices.first().longitude, 1e-9)
        assertEquals(Polyline.length(track.parts[1]), second.endMetres, 1e-6)
        // A source Z value has no verified datum, so it is not carried as an elevation.
        assertTrue(second.vertices.all { it.elevation == null })
    }

    @Test fun stretchIsClampedAndReverseKeepsSourceChainage() {
        val len = SectionChoice.partLength(track, 0)
        val d = SectionChoice.definition(track, "r", SectionDraft(track.id, 0, TravelDirection.REVERSE, startMetres = -50.0, endMetres = len + 99))
        assertEquals(0.0, d.startMetres, 0.0)
        assertEquals(len, d.endMetres, 1e-9)
        val line = SectionChoice.line(d)
        assertEquals(173.01, line.first().lon, 1e-9)
        assertEquals(173.0, line.last().lon, 1e-9)
        val trimmed = SectionChoice.line(SectionChoice.definition(track, "r", SectionDraft(track.id, 0, startMetres = 200.0, endMetres = 400.0)))
        assertEquals(200.0, Polyline.length(trimmed), 0.5)
        // The section feeds the reviewed progress core unchanged.
        val progress = SectionProgress(TrackSection(d))
        val now = ClockReading("b", 5_000_000_000, 1)
        val r = progress.update(PositionFix(-41.0, 173.009, now, "gps", false, 4.0), now)
        assertEquals(ProjectionStatus.MATCHED, r.status)
        assertTrue(r.accepted!!.sectionTravelledMetres < 100)
    }

    @Test fun directionsAreNamedByTheirStartingEnd() {
        assertEquals("west end", SectionChoice.endName(track, 0, TravelDirection.FORWARD))
        assertEquals("east end", SectionChoice.endName(track, 0, TravelDirection.REVERSE))
        assertEquals("south end", SectionChoice.endName(track, 1, TravelDirection.FORWARD))
    }
}
