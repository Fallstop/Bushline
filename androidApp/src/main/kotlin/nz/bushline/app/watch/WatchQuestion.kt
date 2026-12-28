package nz.bushline.app.watch

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Tiles the watch has asked for, and how far the answer has come. [type] is the question's, without the app's bit. */
internal class WatchQuestion(private val type: Int, body: ByteArray, val at: Long) {
    class Message(val type: Int, val body: ByteArray, val tiles: Int)

    private val keys = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).let { from ->
        List(body.size / KEY) { TileKey(from.get().toInt() and 0xff, from.getShort().toInt() and 0xffff, from.getShort().toInt() and 0xffff) }
    }
    /** Another has taken its place. */
    @Volatile var dropped = false
    /** What the watch has yet to take. */
    var message: Message? = null
    private var looked = 0
    /** The next tile, which did not fit in the message before. */
    private var over: ByteArray? = null
    private var missing = 0
    private var sorry = false
    private var sent = 0
    private var messages = 0
    private var bytes = 0
    /** How many tiles this phone drew itself, by the pack it drew them from. */
    private val drawn = LinkedHashMap<String, Int>()

    /**
     * The next message, with as many tiles as fit in [room], or null after the last. The watch waits a few seconds for
     * any word, so the tiles that are ready go once [clock] says that the next ones are slow.
     */
    fun next(tiles: WatchTiles, room: Int, clock: () -> Long): Message? {
        val began = clock()
        val page = WatchLink.bytes(room)
        var count = 0
        while (looked < keys.size && !dropped) {
            if (count > 0 && clock() - began >= SOON_MS) break
            val key = keys[looked]
            val tile = over ?: when (val it = tiles.tile(key)) {
                WatchTile.NotHere -> null
                WatchTile.Sea -> SEA
                // A length of 0 would say that it is sea.
                is WatchTile.Drawn -> it.bytes.takeIf(ByteArray::isNotEmpty)?.also { _ -> it.from?.let { pack -> drawn.merge(pack, 1, Int::plus) } }
            }
            over = null
            if (tile == null || HEAD + tile.size > room) {
                missing++
            } else {
                if (HEAD + tile.size > page.remaining()) { over = tile; break }
                page.put(key.level.toByte()).putShort(key.x.toShort()).putShort(key.y.toShort()).putShort(tile.size.toShort()).put(tile)
                count++
            }
            looked++
        }
        return when {
            dropped -> null
            count > 0 -> Message(TELL or type, page.array().copyOf(page.position()), count)
            missing > 0 && !sorry -> Message(WatchLink.TELL_SORRY, byteArrayOf(type.toByte(), NO_NETWORK), 0).also { sorry = true }
            else -> null
        }
    }

    /** The watch has it. */
    fun taken(it: Message) {
        message = null
        sent += it.tiles
        bytes += it.body.size
        messages++
    }

    override fun toString() = "${if (type == WatchLink.ASK_KEEP) "KEEP" else "TILES"} of ${keys.size}: $sent sent, $missing not here, $bytes bytes in $messages messages" +
        drawn.entries.joinToString("") { (pack, count) -> ", $count drawn from $pack" }

    private companion object {
        const val KEY = 5
        const val HEAD = KEY + 2
        const val TELL = 0x80
        const val NO_NETWORK: Byte = 3
        const val SOON_MS = 1_000L
        val SEA = ByteArray(0)
    }
}
