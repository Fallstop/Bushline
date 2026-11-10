package nz.bushline.app.shell

import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.TravelDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowDefaultsTest {
    /** Two pieces: a short one in the west and a longer one running west to east further on. */
    private val track = DocFeatures.parseTracks(
        """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:M","geometry":{"type":"MultiLineString",
           "coordinates":[[[173.00,-41.0],[173.005,-41.0]],[[173.02,-41.0],[173.06,-41.0]]]},"properties":{"assetId":"M","name":"Two Piece Track"}}]}""",
    ).single()

    @Test fun withNoPositionItIsTheLongestPieceFromItsRecordedStart() {
        val d = FollowDefaults.draft(track, null)
        assertEquals(1, d.partIndex)
        assertEquals(TravelDirection.FORWARD, d.direction)
    }

    @Test fun withAPositionItIsThePieceNearYouFromTheEndNearestYou() {
        assertEquals(TravelDirection.REVERSE, FollowDefaults.draft(track, LatLon(-41.001, 173.059)).direction)
        assertEquals(1, FollowDefaults.draft(track, LatLon(-41.001, 173.059)).partIndex)
        val west = FollowDefaults.draft(track, LatLon(-41.0, 172.999))
        assertEquals(0, west.partIndex)
        assertEquals(TravelDirection.FORWARD, west.direction)
    }

    @Test fun endsWithoutANamedPlaceAreNamedByDirection() {
        val (from, to) = FollowDefaults.ends(track, 1, TravelDirection.FORWARD)
        assertEquals("the west end", FollowDefaults.endName(from, to, null))
        assertEquals("the east end", FollowDefaults.endName(to, from, null))
    }
}
