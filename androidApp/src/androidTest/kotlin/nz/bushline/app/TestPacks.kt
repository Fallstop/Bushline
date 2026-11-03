package nz.bushline.app

import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.pack.InstalledPack
import nz.bushline.app.pack.PackCoverage
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.pack.PackManifest

/** Coverage for chrome tests: the stand-in topo component covers the camera target used there. */
val TEST_COVERAGE = PackCoverage.parse(
    """{"components":[{"id":"topo","coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[173.0,-41.02],[173.1,-41.02],[173.1,-40.92],[173.0,-40.92],[173.0,-41.02]]]}}}]}""",
)

/** A two-part, clipped DOC record, so tests can check parts are offered separately and never joined. */
val TEST_PACK = InstalledPack(
    manifest = PackManifest.parse(
        """{"manifestVersion":1,"packId":"t","revision":"r","coverageLabel":"Partial test coverage; not complete","bbox":[173.0,-41.02,173.1,-40.92],
           "components":[],"sources":[],"missingCoverage":["DEM/elevation"]}""",
    ),
    files = emptyMap(),
    tracks = DocFeatures.parseTracks(
        """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:M","geometry":{"type":"MultiLineString",
           "coordinates":[[[173.05,-40.96],[173.06,-40.96]],[[173.07,-40.96],[173.07,-40.95]]]},"properties":{"assetId":"M","name":"Two Part Track","clipped":true}}]}""",
    ),
    huts = emptyList(),
    coverage = TEST_COVERAGE,
)

/** The same DOC record as the chrome reads it, labelled as demo data like the bundled bridge. */
fun testDoc(pack: InstalledPack) = DocSnapshot(pack.tracks, pack.huts, emptyList(), java.io.File("t"), java.io.File("h"), null, "r", null, "DOC", demo = true)

val TEST_DOC = testDoc(TEST_PACK)
