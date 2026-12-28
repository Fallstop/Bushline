package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import nz.bushline.app.topo.LocalTopo
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.WatchDrawing

/**
 * The closest levels of the watch's map, drawn from the Topo50 that this phone keeps. Only a pack that says what print
 * hides will do. The tiles of a screen share its blocks, so what was unpacked stays for the next tile, and goes after
 * a rest. [tile] is for [worker] alone.
 */
class DrawnTiles(
    private val topo: LocalTopo,
    private val drawing: WatchDrawing,
    /** The names on a tile, as they stand at its end, or null if they are not here. */
    private val names: (TileKey) -> ByteArray?,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    /** Milliseconds. */
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) {
    /** What draws from one pack. [opening] and [reading] are milliseconds, for [log]. */
    private class Kit(val handle: Long, val opening: Long) {
        var level = -1
        var blocks = 0
        var reading = 0L
        var drew = false
    }

    /** The packs to draw from, the newest first. */
    @Volatile private var packs: List<TopoPacks.Pack> = emptyList()
    private val told = HashMap<String, Boolean>()
    /** By pack, the one used last at the end. */
    private val kits = LinkedHashMap<String, Kit>(4, 0.75f, true)
    /** What a kit has failed on, by pack: a tile, or a block of level [BLOCK]. */
    private val faults = HashSet<Pair<String, TileKey>>()
    private var used = 0L
    private var resting: Job? = null

    /** The newest pack to draw from that an area keeps, or "". Says so again when that changes, and until it has once, [tile] has nothing. */
    val kept: Flow<String> = topo.changes.conflate().map { look() }.flowOn(Dispatchers.IO)

    @Synchronized private fun look(): String {
        val here = topo.editions().filter { edition -> told.getOrPut(edition.name) { isTold(edition.pack) } }
        packs = here.map { it.pack }
        return here.firstOrNull { it.kept }?.name.orEmpty()
    }

    private fun isTold(pack: TopoPacks.Pack): Boolean {
        val kit = drawing.open(pack.head)
        if (kit != 0L) drawing.close(kit)
        return kit != 0L
    }

    /**
     * From the first pack with all that the tile needs, for one drawn from half of it would show ground as empty. Open
     * sea is drawn like any other ground, in 4 bytes: the watch shows no difference, it may have a name on it, and a tile
     * of no length could be taken for sea only by mistake.
     */
    fun tile(key: TileKey): WatchTile {
        used = clock()
        // Without them it would pass for ground where nothing has a name.
        val labels = names(key) ?: return WatchTile.NotHere
        for (pack in packs) {
            val code = draw(pack, key) ?: continue
            val bytes = WatchLink.bytes(2 + code.size + labels.size).putShort(code.size.toShort()).put(code).put(labels)
            return WatchTile.Drawn(bytes.array(), pack.pointer.name)
        }
        return WatchTile.NotHere
    }

    /** The tile's pixels, coded, or null if some of its ground is not here or it cannot be drawn. */
    private fun draw(pack: TopoPacks.Pack, key: TileKey): ByteArray? {
        val began = clock()
        val name = pack.pointer.name
        if (faults.size >= MOST_FAULTS || name to key in faults) return null
        val kit = kits[name] ?: open(pack) ?: return null
        if (kit.level != key.level && !drawing.begin(kit.handle, key.level)) return failed(name, key)
        kit.level = key.level
        repeat(ROUNDS) {
            val needs = drawing.needs(kit.handle, key.x, key.y) ?: return failed(name, key)
            if (needs.isEmpty()) return drawing.tile(kit.handle, key.x, key.y)?.also { drew(name, kit, began) } ?: failed(name, key)
            val places = needs.asList().chunked(2) { (x, y) -> TileKey(BLOCK, x, y) }
            // Before any is read, for that is most of the work.
            if (places.any { name to it in faults || !topo.has(name, it.x, it.y) }) return null
            if (!places.all { add(name, kit, it) }) return null
        }
        return null
    }

    private fun open(pack: TopoPacks.Pack): Kit? {
        val began = clock()
        val handle = drawing.open(pack.head)
        if (handle == 0L) return null
        restLater()
        return Kit(handle, clock() - began).also { kits[pack.pointer.name] = it }
    }

    private fun add(pack: String, kit: Kit, at: TileKey): Boolean {
        val began = clock()
        val block = topo.block(pack, at.x, at.y) ?: return false
        if (kit.blocks == 0) kits.filterValues { it.blocks > 0 }.keys.let { if (it.size == KITS) close(it.first()) }
        when (drawing.add(kit.handle, at.x, at.y, block)) {
            WatchDrawing.ADDED -> {
                kit.blocks++
                kit.reading += clock() - began
                return true
            }
            WatchDrawing.DAMAGED -> topo.reject(pack, at.x, at.y, block)
            else -> failed(pack, at)
        }
        return false
    }

    private fun drew(pack: String, kit: Kit, began: Long) {
        if (kit.drew) return
        kit.drew = true
        log("cold kit for $pack: open in ${kit.opening} ms, ${kit.blocks} blocks read in ${kit.reading} ms, first tile in ${clock() - began} ms")
    }

    /**
     * The renderer has a fault of its own there. What that kit held, tens of megabytes, is never given back, so nothing
     * is tried twice, and after a few faults nothing is drawn until the app starts anew.
     */
    private fun failed(pack: String, at: TileKey): ByteArray? {
        faults += pack to at
        close(pack)
        return null
    }

    private fun close(pack: String) { kits.remove(pack)?.let { drawing.close(it.handle) } }

    private fun restLater() {
        if (resting?.isActive == true) return
        resting = scope.launch(worker) {
            while (true) {
                val left = used + REST_MS - clock()
                if (left <= 0) break
                delay(left)
            }
            closeAll()
        }
    }

    private fun closeAll() { kits.keys.toList().forEach(::close) }

    /** No watch asks any more: gives back the memory at once. From any thread. */
    fun rest() { scope.launch(worker) { closeAll() } }

    private companion object {
        const val BLOCK = -1
        /** Of those with blocks, which hold up to some 40 MB each. A second one lets two areas of different editions meet on a screen. */
        const val KITS = 2
        /** The renderer can learn from a block that it needs another, but never of so many in a row. */
        const val ROUNDS = 8
        const val MOST_FAULTS = 4
        const val REST_MS = 10_000L
    }
}
