package nz.bushline.app.doc

import nz.bushline.app.shell.SegmentGrid
import nz.bushline.app.shell.sharedLength
import nz.bushline.app.shell.tracksAlong
import nz.bushline.app.shell.walksOn
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Walks with DOC's lines (the 2026-11-26 guide) against DOC tracks: overlap, not just nearness. */
class GuideLinesTest {
    // Along latitude -41 a degree of longitude is about 84 km, so 0.012° is about 1 km.
    private fun east(lat: Double, from: Double, to: Double, steps: Int = 20) = (0..steps).map { LatLon(lat, from + (to - from) * it / steps) }
    private fun track(id: String, vararg parts: List<LatLon>) = DocTrack(id, id, id, parts.toList(), emptyMap(), null, false)
    private fun walk(id: String, line: List<List<LatLon>>?, at: LatLon? = line?.first()?.first()) =
        GuideRef(id, "walk", id, at, "Easy", "1 hr", 0, 0, bounds = line?.let { BoundingBox.around(it.flatten()) })

    private val main = track("main", east(-41.0, 173.0, 173.024)) // about 2 km

    @Test fun sharedLengthCountsOnlyTheStretchAlongTheOtherLine() {
        val grid = SegmentGrid(main.parts)
        val along = listOf(east(-41.0002, 173.006, 173.018)) // about 1 km, 22 m off the track
        assertEquals(1_010.0, sharedLength(along, grid), 30.0)
        val across = listOf(listOf(LatLon(-41.01, 173.012), LatLon(-40.99, 173.012)))
        assertEquals(0.0, sharedLength(across, grid), 0.0)
    }

    @Test fun aTrackListsWalksThatRunAlongItNotOnesThatCrossIt() {
        val lines = mapOf(
            "along" to listOf(east(-41.0002, 173.006, 173.018)),
            "longer" to listOf(east(-41.0, 172.9, 173.1, steps = 200)), // the track is one stretch of a long walk
            "across" to listOf(listOf(LatLon(-41.02, 173.012), LatLon(-40.98, 173.012))),
            "elsewhere" to listOf(east(-43.0, 171.0, 171.02)),
        )
        val walks = lines.map { (id, l) -> walk(id, l) } + walk("point", null, LatLon(-41.0005, 173.01))
        val found = walksOn(walks, main) { w -> lines[w.id].orEmpty() }.map { it.id }
        assertEquals(listOf("along", "longer", "point"), found)
    }

    @Test fun aShortWalkWhollyOnTheTrackCounts() {
        val short = listOf(east(-41.0, 173.010, 173.012, steps = 4)) // about 170 m, under the 250 m stretch
        assertEquals(listOf("short"), walksOn(listOf(walk("short", short)), main) { short }.map { it.id })
    }

    @Test fun aWalkListsTheTracksAlongItsLineInOrder() {
        val walkLine = listOf(east(-41.0, 173.0, 173.06, steps = 60)) // about 5 km east
        val first = track("first", east(-41.0, 173.0, 173.02))
        val second = track("second", east(-41.0001, 173.02, 173.04))
        val third = track("third", east(-41.0, 173.04, 173.06))
        val crossing = track("crossing", listOf(LatLon(-41.02, 173.03), LatLon(-40.98, 173.03)))
        val doc = DocSnapshot(listOf(third, crossing, first, second), emptyList(), emptyList(), File("t"), File("h"), null, "r", null, "DOC")
        assertEquals(listOf("first", "second", "third"), doc.tracksAlong(walkLine).map { it.id })
        assertTrue(doc.tracksAlong(listOf(east(-43.0, 171.0, 171.02))).isEmpty())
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
        val tracks = nz.bushline.shared.doc.DocFeatures.parseTracks(File(national, "doc-tracks.geojson").readBytes())
        val doc = DocSnapshot(tracks, emptyList(), emptyList(), File("t"), File("h"), null, "r", null, "DOC")
        val coast = guide.walks.first { it.name == "Abel Tasman Coast Track" }
        var started = System.nanoTime()
        val along = doc.tracksAlong(guide.line(coast.id), coast.at, limit = 100)
        println("Abel Tasman Coast Track: ${along.size} tracks in ${(System.nanoTime() - started) / 1_000_000} ms: ${along.map { it.name }}")
        assertTrue(along.isNotEmpty())
        val awaroa = tracks.first { it.name == "Totaranui Camp To Awaroa Hut" }
        started = System.nanoTime()
        val walks = walksOn(guide.walks, awaroa) { guide.line(it.id) }
        println("${awaroa.name}: ${walks.map { it.name }} in ${(System.nanoTime() - started) / 1_000_000} ms")
        assertTrue(coast in walks)
    }
}
