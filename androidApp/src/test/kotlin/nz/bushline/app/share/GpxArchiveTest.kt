package nz.bushline.app.share

import nz.bushline.shared.gpx.GpxFile
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.GpxResult
import nz.bushline.shared.plan.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

class GpxArchiveTest {
    private val points = listOf(Pt(-41.2, 174.7), Pt(-41.3, 174.8))
    private val route = SavedRoute("a", "../../Tūī <Hill>", points, listOf(Leg(LegMode.STRAIGHT, points)), 0, 0)
    private val run = points.mapIndexed { i, p -> RecordedPoint(p.latLon, i * 3_000L, 5.0) }
    private val walk = RecordingSummary("w", "A / B", 0, 9_000, listOf(run, run.map { it.copy(wallMillis = it.wallMillis + 6_000) }), true)
    private val pin = SavedPlace("p", "Kea", Pt(-40.5, 173.4, 72.45, 6_000L), "A & B <c>", 0)

    @Test fun flatUniqueFilesRoundTripWithNotesTimesAndBreaks() {
        val archive = GpxArchive(listOf(route, route.copy(id = "b")), listOf(walk), List(501) { pin.copy(id = "p$it") })
        assertEquals(5, archive.fileCount)
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        val opened = mutableListOf<String>()
        archive.write(out, { opened.add(it.id); it }, { opened.add(it.id); it }) { progress.add(it) }
        assertEquals(listOf("a", "b", "w"), opened)
        assertEquals((0..5).toList(), progress)
        val files = linkedMapOf<String, GpxFile>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                assertNull(files.put(name, (GpxReader.read(zip.readBytes()) as GpxResult.Read).file))
            }
        }
        assertEquals(listOf("Route-001-Tūī Hill.gpx", "Route-002-Tūī Hill.gpx", "Walk-001-A  B.gpx",
            "Places-001.gpx", "Places-002.gpx"), files.keys.toList())
        val read = files.values.toList()
        assertEquals(route.name, read[1].lines.single().name)
        assertEquals(2, read[0].lines.single().pointCount)
        val parts = read[2].lines.single().segments
        assertEquals(2, parts.size)
        assertEquals(9_000L, parts.last().last().t)
        assertEquals(500, read[3].waypoints.size)
        assertEquals(pin.at, read[4].waypoints.single().at)
        assertEquals(pin.note, read[4].waypoints.single().desc)
    }

    @Test fun omittedGroupsAreNeverOpenedAndEmptyExportsAreRejected() {
        val out = ByteArrayOutputStream()
        GpxArchive(places = listOf(pin)).write(out, { error("route") }, { error("walk") })
        assertTrue(out.size() > 0)
        assertThrows(IllegalArgumentException::class.java) {
            GpxArchive().write(ByteArrayOutputStream(), { it }, { it })
        }
    }

    @Test fun damagedFileStopsBeforeOpeningLaterEntries() {
        val opened = mutableListOf<String>()
        val archive = GpxArchive(listOf(route, route.copy(id = "b")), listOf(walk))
        assertThrows(IOException::class.java) {
            archive.write(ByteArrayOutputStream(), { opened.add(it.id); throw IOException() }, { error("walk") })
        }
        assertEquals(listOf("a"), opened)
    }
}
