package nz.bushline.app.offline

import nz.bushline.app.imagery.PmTilesIndex
import nz.bushline.shared.offline.AreaPieces
import java.io.File

/**
 * Which squares of a cell archive part-way in have every tile durable, read from the archive's own directory:
 * a square at [zoom] has arrived once the durable prefix reaches past the last byte of each tile inside it, and
 * of every coarser tile (which the archive stores first). Exact, whatever order the archive keeps its tiles in.
 */
internal class ArchiveSquares private constructor(private val low: Long, private val ends: Map<Long, Long>) {
    fun arrived(durable: Long): Set<Long> = if (durable < low) emptySet() else ends.filterValues { it <= durable }.keys

    companion object {
        private const val MAX_TILES = 1 shl 20

        /** Null until the archive's header and directories are all within the [durable] prefix of [file]. */
        fun read(file: File, zoom: Int, durable: Long): ArchiveSquares? = runCatching {
            if (durable < 127 || file.length() < 127) return null
            val index = PmTilesIndex.open(file)
            val h = index.header
            if (maxOf(h.rootOffset + h.rootLength, h.leafOffset + h.leafLength) > durable) return null
            var low = h.tileDataOffset
            val ends = HashMap<Long, Long>()
            var seen = 0
            for (e in index.ranges()) {
                val end = h.tileDataOffset + e.offset + e.length
                for (i in 0 until e.runLength) {
                    if (++seen > MAX_TILES) return null
                    val (z, x, y) = PmTilesIndex.tileOf(e.tileId + i)
                    if (z < zoom) low = maxOf(low, end)
                    else ends.merge(AreaPieces.squareKey(x shr (z - zoom), y shr (z - zoom)), end, ::maxOf)
                }
            }
            ArchiveSquares(low, ends)
        }.getOrNull()
    }
}
