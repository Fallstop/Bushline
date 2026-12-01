package nz.bushline.app.offline

import nz.bushline.app.imagery.ImageryFixtures
import nz.bushline.app.imagery.PmTilesIndex
import nz.bushline.shared.offline.AreaPieces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveSquaresTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun tileIdsRoundTrip() {
        for (z in 0..14) for (k in 0 until 40) {
            val n = 1L shl z
            val x = (k * 7919L) % n; val y = (k * 104729L + z) % n
            assertEquals(Triple(z, x, y), PmTilesIndex.tileOf(PmTilesIndex.tileId(z, x, y)))
        }
    }

    /** A cell at zoom 1 holding its own tile and every tile below it to zoom 3; squares are at zoom 2. */
    @Test fun aSquareArrivesOnceEveryTileInsideItIsDurable() {
        val tiles = buildList {
            add(Triple(1, 0L, 0L))
            for (z in 2..3) for (x in 0 until (1L shl (z - 1))) for (y in 0 until (1L shl (z - 1))) add(Triple(z, x, y))
        }.sortedBy { PmTilesIndex.tileId(it.first, it.second, it.third) }
        val bodies = tiles.indices.map { i -> ByteArray(100) { (i * 31 + it).toByte() } }
        val bytes = ImageryFixtures.archive(tiles, bodies)
        val file = dir.newFile("cell.part").apply { writeBytes(bytes) }
        val dataStart = bytes.size - tiles.size * 100L

        assertNull("the header is not durable yet", ArchiveSquares.read(file, 2, 100))
        val squares = ArchiveSquares.read(file, 2, bytes.size.toLong())!!
        assertEquals(4, squares.arrived(bytes.size.toLong()).size)
        assertTrue("nothing before the coarser tiles", squares.arrived(dataStart).isEmpty())

        // Tiles are stored in Hilbert order per zoom; durable up to the end of the n-th zoom-3 tile.
        val z3 = tiles.withIndex().filter { it.value.first == 3 }
        val firstSquareDone = z3.take(4).last().index
        val durable = dataStart + (firstSquareDone + 1) * 100L
        val arrived = squares.arrived(durable)
        val (z, x, y) = z3.first().value
        assertEquals(setOf(AreaPieces.squareKey(x shr (z - 2), y shr (z - 2))), arrived)
        assertTrue(squares.arrived(durable - 1).isEmpty())
    }
}
