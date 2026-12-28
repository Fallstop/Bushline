package nz.bushline.app.watch

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.zip.CRC32

/** A tile of the watch's map: [level] 0 to 7 for 4 to 512 m to the pixel, and its place in that level's grid. */
data class TileKey(val level: Int, val x: Int, val y: Int)

/** What this phone has for a tile. */
sealed interface WatchTile {
    /** Not on this phone. It may be land, so the watch must not be told that it is sea. */
    data object NotHere : WatchTile
    data object Sea : WatchTile
    /** The tile as the watch takes it: pixels, then names. */
    class Drawn(val bytes: ByteArray) : WatchTile
}

/** What the watch is told this phone can answer: the edition of its map, and a bit for each type of question. */
data class Holding(val edition: Int, val answers: Int)

/** Where the watch's tiles come from. */
interface WatchTiles {
    /** Says nothing until this phone has looked at what it has. */
    val holding: Flow<Holding>
    /** May wait for the disk. */
    fun tile(key: TileKey): WatchTile
}

/** The tiles of the base file: 32 m to the pixel and wider. */
class BaseTiles(private val held: StateFlow<WatchBase.Held?>) : WatchTiles {
    override val holding = held.filterNotNull().map { it.pack?.let { pack -> Holding(edition(pack.name), ANSWERS) } ?: NOTHING }

    override fun tile(key: TileKey): WatchTile {
        // Closer in, the base has only names.
        if (key.level !in WIDE) return WatchTile.NotHere
        val bytes = read(key) ?: return WatchTile.NotHere
        return if (bytes.isEmpty()) WatchTile.Sea else WatchTile.Drawn(bytes)
    }

    /** The names on a tile closer than those of [tile], as they stand at its end: empty if it has none, null if this phone cannot tell. */
    fun names(key: TileKey): ByteArray? {
        if (key.level !in 0 until WIDE.first) return null
        val bytes = read(key) ?: return null
        // The length of the pixels comes first, and there are none.
        return if (bytes.isEmpty()) bytes else bytes.copyOfRange(2, bytes.size)
    }

    private fun read(key: TileKey): ByteArray? = try {
        held.value?.pack?.tile(4 shl key.level, key.x, key.y)
    } catch (_: IOException) {
        // Damaged, or a newer file has just taken its place.
        null
    }

    companion object {
        private val WIDE = 3..7
        private const val ANSWERS = (1 shl WatchLink.ASK_TILES) or (1 shl WatchLink.ASK_KEEP)
        private val NOTHING = Holding(0, 0)
        /** Another whenever this app draws the same ground in another way, so that the watch asks for its tiles again. */
        private const val DRAWING = 1

        /** The CRC-32 of what the map is made from: the base file, and the newest Topo pack kept that can be drawn from. */
        internal fun edition(base: String, topo: String = ""): Int =
            CRC32().apply { update("$DRAWING|$base|$topo".toByteArray()) }.value.toInt()
    }
}
