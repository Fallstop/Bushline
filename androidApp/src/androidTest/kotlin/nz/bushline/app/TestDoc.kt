package nz.bushline.app

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.doc.DocTrack

/** DOC data for chrome tests, as the chrome reads it from a national snapshot. */
fun testDoc(tracks: List<DocTrack>) = DocSnapshot(tracks, emptyList(), emptyList(), java.io.File("t"), java.io.File("h"), null, "r", null, "DOC")

/** A two-part, clipped DOC record, so tests can check parts are offered separately and never joined. */
val TEST_DOC = testDoc(DocFeatures.parseTracks(
    """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:M","geometry":{"type":"MultiLineString",
       "coordinates":[[[173.05,-40.96],[173.06,-40.96]],[[173.07,-40.96],[173.07,-40.95]]]},"properties":{"assetId":"M","name":"Two Part Track","clipped":true}}]}""",
))
