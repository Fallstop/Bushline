package nz.bushline.app.map

import kotlinx.serialization.json.*
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Test

class TrailOverlayTest {
    private val line = List(3 * TrailOverlay.BLOCK + 3) { LatLon(-41.0, 173.0 + it / 100_000.0) }

    /** Count edges, not vertices. The tail reuses the last position of the prefix. */
    private fun edges(json: String) = Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray.flatMap { feature ->
        feature.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
            .map { it.jsonArray[0].jsonPrimitive.double }.zipWithNext()
    }

    @Test fun atEveryBlockBoundaryIncludingAGapTheRenderedEdgesMatchTheRecordingExactly() {
        for (gap in listOf(0, 1, 253, 255, 256, 257, 258, 500, 512, 514)) {
            var previous = TrailOverlay.EMPTY
            for (n in listOf(1, 10, 254, 255, 256, 257, 258, 511, 512, 513, 515, 766, 771)) {
                val runs = listOf(line.subList(0, minOf(gap, n)), line.subList(minOf(gap, n), n)).filter { it.isNotEmpty() }
                val drawing = previous.extend(runs, n)
                val expected = runs.flatMap { run -> run.map { it.lon }.zipWithNext() }
                if (previous.prefixSize == drawing.prefixSize) assertSame(previous.earlier, drawing.earlier)
                assertEquals("n=$n gap=$gap", expected, edges(drawing.earlier) + edges(drawing.recent))
                assertTrue(edges(drawing.recent).size <= TrailOverlay.BLOCK)
                previous = drawing
            }
        }
    }

    @Test fun redrawingALongTraceReadsOnlyTheNewTailOnTheNextFix() {
        val times = 8 * 60 * 60 / 4
        var reads = 0
        fun lineOf(size: Int) = object : AbstractList<LatLon>() {
            override val size = size
            override fun get(index: Int): LatLon { reads++; return LatLon(-41.0 + index * 1e-6, 173.0) }
        }
        val first = TrailOverlay.EMPTY.extend(listOf(lineOf(times)), times)
        assertEquals(times + 1, reads)
        reads = 0
        val next = first.extend(listOf(lineOf(times + 1)), times + 1)
        assertSame(first.earlier, next.earlier)
        assertEquals(34, reads)
    }
}
