package nz.bushline.app.doc

import nz.bushline.app.shell.WalkIndex
import nz.bushline.app.shell.lengthOf
import nz.bushline.app.shell.mainLine
import nz.bushline.app.shell.nearBox
import nz.bushline.app.shell.pieceOfWalk
import nz.bushline.app.shell.sharesStretch
import nz.bushline.app.shell.toLines
import nz.bushline.app.shell.ChainageIndex
import nz.bushline.app.shell.tracksOf
import nz.bushline.app.shell.walkOrder
import nz.bushline.app.shell.walkStart
import nz.bushline.app.shell.walksOn
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos

/**
 * Walks with DOC's lines against DOC tracks. The cases are the website's web/test/walkGeometry.test.ts (4edc5f9),
 * so both clients list the same tracks for a walk.
 */
class GuideLinesTest {
    // About 1 km east-west at 41° S, as a three-vertex line.
    private val lat = -41.0
    private fun east(m: Double) = m / (111320 * cos(Math.toRadians(lat)))
    private fun north(m: Double) = m / 110574
    private fun at(eastM: Double, northM: Double = 0.0) = LatLon(lat + north(northM), 173 + east(eastM))
    private fun line(fromM: Int, toM: Int, offsetN: Int = 0) =
        listOf(at(fromM.toDouble(), offsetN.toDouble()), at((fromM + toM) / 2.0, offsetN.toDouble()), at(toM.toDouble(), offsetN.toDouble()))
    private fun track(id: String, vararg parts: List<LatLon>) = DocTrack(id, id, id, parts.toList(), emptyMap(), null, false)
    private fun walk(lines: List<List<LatLon>>, marker: LatLon? = null) = WalkIndex(lines, marker)

    @Test fun lengthsAndDistancesInMetres() {
        assertEquals(1000.0, lengthOf(listOf(line(0, 1000))), 2.0)
        assertEquals(100.0, toLines(at(500.0, 100.0), listOf(line(0, 1000))), 1.0)
        val near = ChainageIndex(listOf(line(0, 1000)))
        assertEquals(25.0, near.distance(at(500.0, 25.0)), 1.0)
        assertEquals(Double.POSITIVE_INFINITY, near.distance(at(500.0, 5000.0)), 0.0)
        val b = BoundingBox.around(line(0, 1000))!!
        assertTrue(nearBox(at(500.0, 140.0), b, 150.0))
        assertTrue(!nearBox(at(500.0, 160.0), b, 150.0))
    }

    @Test fun aTrackSharesAStretchByRunningAlongNotTouchingCrossingOrRunningBeside() {
        val walkLine = listOf(line(0, 5000))
        assertTrue(sharesStretch(listOf(line(1000, 2000, 10)), walkLine) > 900)
        assertEquals(0.0, sharesStretch(listOf(line(5000, 9000)), walkLine), 0.0)
        assertEquals(0.0, sharesStretch(listOf(listOf(at(2500.0, -2000.0), at(2500.0, 2000.0))), walkLine), 0.0)
        assertEquals(0.0, sharesStretch(listOf(line(0, 5000, 100)), walkLine), 0.0)
        assertTrue("a short walk on a long track counts by half its own length", sharesStretch(listOf(line(0, 10000)), listOf(line(3000, 3200))) > 150)
    }

    @Test fun theMainLineJoinsPartsStoredOutOfOrderAndReversed() {
        val main = mainLine(listOf(line(2000, 4000).reversed(), line(4000, 6000), line(0, 2000).reversed()), at(0.0))
        assertEquals(6000.0, lengthOf(listOf(main)), 5.0)
        assertEquals(line(0, 2000)[0], main[0])
    }

    @Test fun theMainLineLeavesOffSideTripsAndFragmentsAndRunsFromThePin() {
        val spur = listOf(at(3000.0), at(3000.0, 500.0))
        val main = mainLine(listOf(line(2500, 2600, 5), line(3000, 6000), spur, line(0, 3000)), at(6000.0))
        assertEquals(6000.0, lengthOf(listOf(main)), 5.0)
        assertEquals(line(3000, 6000)[2], main[0])
    }

    @Test fun piecesComeInOrderAlongTheWalkWhateverOrderDocStoresTheParts() {
        val w = walk(listOf(line(2000, 4000).reversed(), line(4000, 6000), line(0, 2000)), at(0.0))
        val pieces = listOf(line(4000, 6000), line(0, 2000), line(2000, 4000)).map { pieceOfWalk(listOf(it), w)!! }
        assertEquals(listOf(4, 0, 2), pieces.map { Math.round(it.along / 1000).toInt() })
        assertTrue(pieces.all { it.shared > 1900 })
    }

    @Test fun aSpurOffTheWalkIsNotAPieceOfIt() {
        assertNull(pieceOfWalk(listOf(listOf(at(3000.0), at(3000.0, 75.0))), walk(listOf(line(0, 6000)))))
    }

    @Test fun aShortPieceWhollyOnTheMainLineCountsALongTrackSharingUnder150MetresDoesNot() {
        val w = walk(listOf(line(0, 6000)))
        assertNotNull(pieceOfWalk(listOf(line(3000, 3120)), w))
        assertNull(pieceOfWalk(listOf(listOf(at(1000.0), at(1100.0), at(1100.0, 1900.0))), w))
        assertNotNull(pieceOfWalk(listOf(listOf(at(1000.0), at(1200.0), at(1200.0, 1800.0))), w))
    }

    @Test fun walkingOrderFollowsPartsAcrossGapsFromTheStart() {
        val parts = listOf(line(4600, 6000).reversed(), line(0, 2000), line(2300, 4300).reversed())
        val order = walkOrder(parts, at(0.0))
        assertEquals(line(0, 2000)[0], order.first())
        assertEquals(line(4600, 6000)[2], order.last())
        val w = walk(parts, at(0.0))
        val along = listOf(line(4600, 6000), line(2300, 4300), line(0, 2000)).map { pieceOfWalk(listOf(it), w)!!.along }
        assertTrue("order $along", along[2] < along[1] && along[1] < along[0])
    }

    @Test fun theWalkStartsAtTheExtremeEndNearerThePinEvenMidWalk() {
        val parts = listOf(line(2300, 4300), line(0, 2000), line(4600, 6000))
        assertEquals(line(0, 2000)[0], walkStart(parts, at(1500.0)))
        assertEquals(line(4600, 6000)[2], walkStart(parts, at(4500.0)))
    }

    @Test fun aShortPieceOnASideTripIsLeftOutALongSideTripSitsWhereItLeaves() {
        val w = walk(listOf(line(0, 6000), listOf(at(3000.0), at(3000.0, 2000.0))), at(0.0))
        assertNull(pieceOfWalk(listOf(listOf(at(3000.0, 1000.0), at(3000.0, 1100.0))), w))
        assertTrue(pieceOfWalk(listOf(listOf(at(3000.0, 600.0), at(3000.0, 2000.0))), w)!!.along > 3000)
    }

    private fun ref(id: String, lines: List<List<LatLon>>?, point: LatLon? = lines?.first()?.first()) =
        GuideRef(id, "walk", id, point, "Easy", "1 hr", 0, 0, bounds = lines?.let { BoundingBox.around(it.flatten()) })

    @Test fun aWalkPageListsPiecesInWalkingOrderAndAPointWalkTheTracksNearIt() {
        val doc = DocSnapshot(listOf(track("third", line(4000, 6000)), track("crossing", listOf(at(3000.0, -2000.0), at(3000.0, 2000.0))),
            track("first", line(0, 2000)), track("second", line(2000, 4000, 10)), track("far", line(0, 2000, 350))),
            emptyList(), emptyList(), File("t"), File("h"), null, "r", null, "DOC")
        val lines = listOf(line(0, 6000))
        assertEquals(listOf("first", "second", "third"), doc.tracksOf(ref("w", lines, at(0.0)), lines).map { it.id })
        assertEquals("a point walk: within 300 m, nearest first", listOf("first", "far"),
            doc.tracksOf(ref("p", null, at(1000.0, 100.0)), emptyList()).map { it.id })
    }

    @Test fun aTrackPageListsWalksMostSharedFirstThenPointWalksNearestFirst() {
        val t = track("t", line(0, 5000))
        val lines = mapOf("long" to listOf(line(0, 5000)), "short" to listOf(line(1000, 2000)), "crossing" to listOf(listOf(at(2500.0, -2000.0), at(2500.0, 2000.0))))
        val walks = lines.map { (id, l) -> ref(id, l) } + ref("pointFar", null, at(100.0, 140.0)) + ref("pointNear", null, at(100.0, 20.0)) +
            ref("pointOff", null, at(100.0, 400.0))
        assertEquals(listOf("long", "short", "pointNear", "pointFar"), walksOn(walks, t) { lines[it.id].orEmpty() }.map { it.id })
    }

    /**
     * Opt-in, with `BUSHLINE_DOC_GUIDE_OUT` (a 2026-11-26 or later build) and `BUSHLINE_DOC_NATIONAL_OUT`: the
     * Abel Tasman Coast Track walk against the national tracks, and a track's walks, timed on this JVM.
     */
    @Test fun realWalksAgainstRealTracks() {
        val guideDir = System.getenv("BUSHLINE_DOC_GUIDE_OUT")?.let(::File)
        val national = System.getenv("BUSHLINE_DOC_NATIONAL_OUT")?.let(::File)
        org.junit.Assume.assumeTrue(guideDir?.isDirectory == true && national?.isDirectory == true)
        val guide = DocGuide.read(mapOf("walks" to File(guideDir, "guide-walks.geojson")), null, "r", null, "DOC")
        // The source builder prefixes DOC files. The published replay shares
        // tracks.geojson with the vector tile test so it only needs one copy.
        val source = File(national, "doc-tracks.geojson").takeIf(File::isFile) ?: File(national, "tracks.geojson")
        val tracks = nz.bushline.shared.doc.DocFeatures.parseTracks(source.readBytes())
        val doc = DocSnapshot(tracks, emptyList(), emptyList(), File("t"), File("h"), null, "r", null, "DOC")
        val coast = guide.walks.first { it.name == "Abel Tasman Coast Track" }
        var started = System.nanoTime()
        val along = doc.tracksOf(coast, guide.line(coast.id))
        println("Abel Tasman Coast Track: ${along.size} tracks in ${(System.nanoTime() - started) / 1_000_000} ms: ${along.map { it.name }}")
        assertTrue(along.isNotEmpty())
        assertTrue("a 75 m spur, 76% on the walk, is not a piece of it", along.none { it.name == "Stilwell Bay Track" })
        val awaroa = tracks.first { it.name == "Totaranui Camp To Awaroa Hut" }
        started = System.nanoTime()
        val walks = walksOn(guide.walks, awaroa) { guide.line(it.id) }
        println("${awaroa.name}: ${walks.map { it.name }} in ${(System.nanoTime() - started) / 1_000_000} ms")
        assertTrue(coast in walks)
    }
}
