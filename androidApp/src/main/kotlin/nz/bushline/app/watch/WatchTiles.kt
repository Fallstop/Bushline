package nz.bushline.app.watch

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onCompletion
import java.io.IOException
import java.util.zip.CRC32

/** A tile of the watch's map: [level] 0 to 7 for 4 to 512 m to the pixel, and its place in that level's grid. */
data class TileKey(val level: Int, val x: Int, val y: Int)

/** What this phone has for a tile. */
sealed interface WatchTile {
    /** Not on this phone. It may be land, so the watch must not be told that it is sea. */
    data object NotHere : WatchTile
    data object Sea : WatchTile
    /** The tile as the watch takes it: pixels, then names. [from]: the pack that this phone drew it from, for the log. */
    class Drawn(val bytes: ByteArray, val from: String? = null) : WatchTile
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

/** The whole map: [base] at 32 m to the pixel and wider, and [drawn] closer in. */
class PhoneTiles(private val base: BaseTiles, private val drawn: DrawnTiles) : WatchTiles {
    /** Without the base there are no names for what could be drawn, so there is nothing. */
    override val holding = combine(base.held.filterNotNull(), drawn.kept) { held, topo ->
        held.pack?.let { Holding(edition(it.name, topo), ANSWERS) } ?: NOTHING
    }.onCompletion { drawn.rest() }

    override fun tile(key: TileKey) = if (key.level in BaseTiles.CLOSE) drawn.tile(key) else base.tile(key)

    companion object {
        private const val ANSWERS = (1 shl WatchLink.ASK_TILES) or (1 shl WatchLink.ASK_KEEP)
        private val NOTHING = Holding(0, 0)
        /** Another whenever this app draws the same ground in another way, so that the watch asks for its tiles again. */
        private const val DRAWING = 1

        /** The CRC-32 of what the map is made from: the base file, and the newest Topo pack kept that can be drawn from. */
        internal fun edition(base: String, topo: String): Int =
            CRC32().apply { update("$DRAWING|$base|$topo".toByteArray()) }.value.toInt()
    }
}

/** The tiles of the base file: 32 m to the pixel and wider. */
class BaseTiles(val held: StateFlow<WatchBase.Held?>) {
    fun tile(key: TileKey): WatchTile {
        if (key.level !in WIDE) return WatchTile.NotHere
        val bytes = read(key) ?: return WatchTile.NotHere
        return if (bytes.isEmpty()) WatchTile.Sea else WatchTile.Drawn(bytes)
    }

    /** The names on a tile closer than those of [tile], as they stand at its end: empty if it has none, null if this phone cannot tell. */
    fun names(key: TileKey): ByteArray? {
        if (key.level !in CLOSE) return null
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
        /** The levels at which the base has only names. */
        val CLOSE = 0..2
        private val WIDE = 3..7
    }
}
