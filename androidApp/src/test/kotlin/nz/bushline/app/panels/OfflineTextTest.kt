package nz.bushline.app.panels

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.map.AreaFeatures
import nz.bushline.app.map.AreaLook
import nz.bushline.app.map.AreaShape
import nz.bushline.app.offline.AreaJobUi
import nz.bushline.app.offline.JobPhase
import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.offline.Piece
import nz.bushline.shared.tileapi.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineTextTest {
    private fun job(phase: JobPhase, done: Long = 36_100_000, total: Long = 69_700_000, message: String? = null) =
        AreaJobUi(phase, done, total, message, update = false)

    @Test fun aDownloadSaysWhereItIsInOneLine() {
        assertEquals("51% · 36.1 MB of 69.7 MB", jobText(job(JobPhase.Running), null))
        assertEquals("51% · 36.1 MB of 69.7 MB · 50 s left", jobText(job(JobPhase.Running), 41))
        assertEquals("Paused · 51% · 36.1 MB of 69.7 MB", jobText(job(JobPhase.Paused), null))
        assertEquals("Waiting for a connection · 51%", jobText(job(JobPhase.WaitingForNetwork), null))
        assertEquals("Stopped · 36.1 MB kept", jobText(job(JobPhase.Cancelled), null))
        assertEquals("No room", jobText(job(JobPhase.Failed, message = "No room"), null))
        assertEquals("Queued after the current download", jobText(job(JobPhase.Queued, 0, 0), null))
        listOf(JobPhase.Running, JobPhase.Paused, JobPhase.WaitingForNetwork).forEach { p ->
            val text = jobText(job(p), 3600)
            assertFalse("no dashes or hedging: $text", text.contains('–') || text.contains('—') || text.contains("about"))
        }
    }

    @Test fun theMapSaysTheStateUnderTheName() {
        assertEquals("51%", stateWord(job(JobPhase.Running)))
        assertEquals("No connection", stateWord(job(JobPhase.WaitingForNetwork)))
        assertEquals(AreaLook.Queued, look(job(JobPhase.Starting)))
        assertEquals(AreaLook.Ready, look(null))
    }

    @Test fun storageRuleTicksAtWholeSteps() {
        assertEquals(StorageScale(100_000_000, 500_000_000), StorageScale.of(402_000_000, 1000f, 150f))
        assertEquals(StorageScale(1_000_000, 4_000_000), StorageScale.of(3_200_000, 1000f, 64f))
        assertEquals(StorageScale(1_000_000_000, 5_000_000_000), StorageScale.of(4_100_000_000, 400f, 64f))
        assertEquals("0", StorageScale.label(0)); assertEquals("200 MB", StorageScale.label(200_000_000))
        assertEquals("2 GB", StorageScale.label(2_000_000_000)); assertEquals("1.5 GB", StorageScale.label(1_500_000_000))
    }

    @Test fun featuresAreValidGeoJsonWithAKindEach() {
        val ring = listOf(Point(172.0, -41.0), Point(172.1, -41.0), Point(172.1, -40.9), Point(172.0, -40.9))
        val half = listOf(Point(172.0, -41.0), Point(172.05, -41.0), Point(172.05, -40.9), Point(172.0, -40.9))
        val pieces = listOf(Piece("t", "topo", "topo/a/0", 10, listOf(ring)), Piece("a", "aerial", "aerial/cells", 100, listOf(ring)))
        val fill = AreaFill(pieces, mapOf("t" to 10L, "a" to 40L), arrived = mapOf("a" to listOf(half)), grids = mapOf("a" to listOf(half, ring)))
        for (grid in listOf(false, true)) {
            val json = AreaFeatures.build(listOf(
                AreaShape("x\"1", "Name \"q\"\n42%", ring, AreaLook.Running, fill, chosen = true),
                AreaShape("y", "Ready one", ring, AreaLook.Ready, null),
            ), grid)
            val features = Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray.map { it.jsonObject }
            val kinds = features.map { it.getValue("properties").jsonObject.getValue("k").jsonPrimitive.content }
            assertEquals(2, kinds.count { it == "area" })
            assertTrue("$kinds", "now" in kinds && "fill" in kinds)
            if (grid) assertTrue("the grid shows the cell's squares", "cell" in kinds)
            val label = features.first().getValue("properties").jsonObject.getValue("t").jsonPrimitive.content
            assertEquals("Name \"q\"\n42%", label)
        }
    }
}
