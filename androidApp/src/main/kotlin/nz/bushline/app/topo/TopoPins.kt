package nz.bushline.app.topo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Topo pack tiles kept for offline areas, never evicted. Each area lists its tiles in a small file: `<id>.have`
 * for what it has and `<id>.next` for a download not yet finished. A block stays on disk while any area lists
 * it. A pack's header and pointer are kept beside its blocks, so an area still draws after a newer pack appears.
 */
class TopoPins(
    private val dir: File,
    private val reserveBytes: Long = 16L shl 20,
    private val disk: DurableFiles = DurableFiles(),
    private val recent: File? = null,
    private val legacyIndex: (ByteArray) -> Boolean = { TopoPacks.legacyIndex(it) },
    private val decoder: (ByteArray, Array<ByteArray>) -> Long = { head, bytes -> TopoNative.checkBlocks(head, bytes) },
) {
    /** One pack's tiles in an area, five numbers each as [TopoIndex.tilesIn] gives them. */
    class Need(val pack: TopoPacks.Pack, val tiles: LongArray)

    data class SetInfo(
        val packs: List<String>, val tiles: Int, val bytes: Long, val fetch: Long, val missing: Long, val missingIndex: Boolean = false,
    ) {
        val done get() = (fetch - missing).coerceIn(0, fetch)
    }

    /** [ownBytes] is what removing the area frees: blocks no other area lists. */
    data class AreaPins(val installed: SetInfo?, val pending: SetInfo?, val ownBytes: Long)

    /** [keptBytes] counts finished areas' blocks once each; [diskBytes] is everything here, unfinished downloads too. */
    data class Status(val areas: Map<String, AreaPins> = emptyMap(), val keptBytes: Long = 0, val diskBytes: Long = 0)

    /** A pack some finished area keeps. */
    data class Kept(val name: String, val slot: Int, val built: String?)

    private val areas = File(dir, "areas")
    private val packs = File(dir, "packs")
    @Volatile private var kept: List<Kept>? = null
    /** Called after the packs finished areas keep may have changed. */
    @Volatile var onChange: () -> Unit = {}

    init { areas.mkdirs(); packs.mkdirs() }

    /** A kept block of [pack], or null when no area has it. */
    fun block(pack: String, level: Int, tx: Int, ty: Int, length: Int): ByteArray? {
        val file = file(pack, level, tx, ty)
        if (file.length() != length.toLong()) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size == length }
    }

    /** Where a kept block is, if any area has it. It is renamed into place, so a file there is whole. */
    internal fun file(pack: String, level: Int, tx: Int, ty: Int) = blockFile(pack, level.toLong(), tx.toLong(), ty.toLong())

    /** Keep the receipt. The area now reports the damaged block as missing,
     * and repair downloads just that gap, including for overlapping areas. */
    internal fun reject(pack: String, level: Int, tx: Int, ty: Int, bytes: ByteArray) {
        val file = file(pack, level, tx, ty)
        if (synchronized(this) { file.discardMatching(bytes) }) onChange()
    }

    /**
     * A pre-trip check reads every block, even the same-length ones. Decode
     * in small batches on the caller's I/O thread. Never hold the receipt lock
     * across a long read or JNI. A concurrent repair wins the byte comparison.
     */
    internal fun verify(
        id: String,
        check: () -> Unit,
        progress: (Long) -> Unit,
        validate: (ByteArray, Array<ByteArray>) -> Long = decoder,
    ) {
        val set = synchronized(this) { read(have(id)) } ?: throw IOException("No Topo receipt")
        var changed = false
        try {
            for ((name, tiles) in set.packs) {
                check()
                val head = pack(name)?.head
                if (head == null) {
                    // Keep the receipt and every tile. Replanning can restore
                    // the index from the live pack without refetching the map.
                    kept = null
                    changed = true
                    forEach(tiles) { i -> progress(tiles[i * 5 + 4]) }
                    continue
                }
                val batch = TopoBlocks(head, validate) { _, file, bytes, ok ->
                    if (!ok && synchronized(this) { file.discardMatching(bytes) }) changed = true
                    progress(bytes.size.toLong())
                }
                forEach(tiles) { i ->
                    check()
                    val size = tiles[i * 5 + 4]
                    val file = blockFile(name, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2])
                    if (file.length() == size) batch.add(i, file, size) else progress(size)
                }
                check()
                batch.flush()
            }
        } finally {
            if (changed) onChange()
        }
    }

    private fun recentPack(pack: String) = recent?.let { File(it, pack).takeIf(File::isDirectory) }
    private fun cached(root: File, t: LongArray, i: Int) = File(root, "${t[i * 5]}/${t[i * 5 + 1]}_${t[i * 5 + 2]}")

    /** The ordinary cache may be evicted before a quote is accepted. Count
     * it while present, then use only validated blocks in the actual plan. */
    fun missingBytes(pack: String, tiles: LongArray): Long {
        val saved = File(packs, pack).isDirectory
        val browse = recentPack(pack)
        var total = 0L
        forEach(tiles) { i ->
            val size = tiles[i * 5 + 4]
            if ((!saved || blockFile(pack, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2]).length() != size) &&
                (browse == null || cached(browse, tiles, i).length() != size)) total += size
        }
        return total
    }

    /** Commit the receipt before adopting disposable files. An interruption
     * at any point leaves the normal resumable plan and all prior maps intact. */
    @Synchronized fun plan(id: String, needs: List<Need>) {
        val fetch = needs.sumOf { missingBytes(it.pack.pointer.name, it.tiles) }
        if (fetch > 0 && dir.usableSpace - fetch < reserveBytes) throw IOException("Insufficient storage")
        needs.forEach { keep(it.pack) }
        val targets = needs.associate { it.pack.pointer.name to it.tiles }
        fun receipt(bytes: Long) = disk.write(next(id), PinSet(bytes, targets).bytes())
        receipt(fetch)
        if (recent != null) {
            var actual = 0L
            for (need in needs) {
                val name = need.pack.pointer.name
                val t = need.tiles
                recentPack(name)?.let { root -> adopt(root, need) }
                actual += missing(name, t).sumOf { t[it * 5 + 4] }
            }
            if (actual != fetch) receipt(actual)
        }
    }

    private fun adopt(root: File, need: Need) {
        val t = need.tiles
        val name = need.pack.pointer.name
        val batch = TopoBlocks(need.pack.head, decoder) { i, file, bytes, ok ->
            // Write and fsync in durable storage first. Android can reclaim
            // the cache, including between checking the size and opening it.
            if (ok) write(name, t, i, bytes, 0)
            file.delete()
        }
        forEach(t) { i ->
            val file = cached(root, t, i)
            val size = t[i * 5 + 4]
            if (file.length() == size) {
                val pin = blockFile(name, t[i * 5], t[i * 5 + 1], t[i * 5 + 2])
                if (pin.length() == size) file.delete()
                else batch.add(i, file, size, disposable = true)
            }
        }
        batch.flush()
    }

    /**
     * Downloads area [id]'s planned blocks that are not on disk, adjacent ones in one range request, then makes
     * them the area's. [get] reads a byte range of a pack's URL; [check] throws to stop; [progress] gets bytes kept.
     */
    fun fetch(id: String, get: (String, LongRange) -> ByteArray, check: () -> Unit,
              kept: (pack: String, tiles: LongArray, batch: List<Int>) -> Unit = { _, _, _ -> }, progress: (Long) -> Unit) {
        val set = synchronized(this) { pending(id) } ?: return
        for ((name, tiles) in set.packs) {
            val pointer = pack(name)?.pointer ?: throw IOException("Unreadable Topo index")
            for (batch in batches(tiles, missing(name, tiles))) {
                check()
                val start = tiles[batch.first() * 5 + 3]
                val end = tiles[batch.last() * 5 + 3] + tiles[batch.last() * 5 + 4]
                if (pointer.bytes > 0 && end > pointer.bytes) throw IOException("Topo block exceeds pack length")
                val bytes = get(pointer.url, start until end)
                if (bytes.size.toLong() != end - start) throw IOException("Topo blocks came back short")
                synchronized(this) { for (i in batch) write(name, tiles, i, bytes, (tiles[i * 5 + 3] - start).toInt()) }
                progress(bytes.size.toLong())
                kept(name, tiles, batch)
            }
        }
        synchronized(this) {
            val now = pending(id) ?: return
            if (set.fetch != now.fetch || set.packs.keys != now.packs.keys ||
                set.packs.any { (name, t) -> !t.contentEquals(now.packs[name]) }) {
                throw IOException("Topo download plan changed")
            }
            if (now.packs.any { (name, tiles) -> missing(name, tiles).isNotEmpty() }) throw IOException("Topo blocks went missing")
            disk.move(next(id), have(id))
            collect()
        }
        onChange()
    }

    /**
     * One pack of an unfinished download: its header, the planned tiles, which of them are on disk, and which
     * another area already keeps (so this download never fetched them).
     */
    class Planned(val pack: String, val head: ByteArray?, val tiles: LongArray, val kept: BooleanArray, val held: BooleanArray)

    /**
     * Area [id]'s unfinished download, pack by pack, or null when it has none; with [finished], the blocks it
     * already has when nothing is pending (its Topo is in while the rest of the area is still coming). Read-only.
     */
    @Synchronized fun planned(id: String, finished: Boolean = false): List<Planned>? {
        val set = read(next(id)) ?: (if (finished) read(have(id)) else null) ?: return null
        val others = HashSet<String>()
        (ids() - id).mapNotNull { read(have(it)) }.forEach { s -> s.packs.forEach { (n, t) -> forEach(t) { i -> others += key(n, t, i) } } }
        return set.packs.map { (name, t) ->
            val missing = missing(name, t).toHashSet()
            Planned(name, runCatching { File(packs, "$name/head").boundedBytes(TopoPacks.MAX_HEAD) }.getOrNull(), t,
                BooleanArray(t.size / 5) { it !in missing }, BooleanArray(t.size / 5) { key(name, t, it) in others })
        }
    }

    /** Drops area [id]'s unfinished download; what it has stays. */
    @Synchronized fun discardPending(id: String) { disk.delete(next(id)); collect() }

    /** Forgets area [id] entirely. */
    fun remove(id: String) {
        synchronized(this) { disk.delete(next(id)); disk.delete(have(id)); collect() }
        onChange()
    }

    /** Areas with anything listed here. */
    @Synchronized fun ids(): Set<String> = areas.list().orEmpty().filter { '~' !in it }.mapNotNull {
        it.removeSuffix(".have").takeIf { s -> s != it } ?: it.removeSuffix(".next").takeIf { s -> s != it }
    }.toSet()

    @Synchronized fun status(): Status {
        val ids = ids()
        val have = ids.associateWith { read(have(it)) }
        val next = ids.associateWith { read(next(it)) }
        // How many areas list each block, counting an area once even when both its sets do.
        val listed = HashMap<String, Int>()
        for (id in ids) {
            val keys = HashSet<String>()
            listOfNotNull(have[id], next[id]).forEach { s -> s.packs.forEach { (n, t) -> forEach(t) { i -> keys += key(n, t, i) } } }
            keys.forEach { listed.merge(it, 1, Int::plus) }
        }
        val indexed = keptPacks().mapTo(HashSet()) { it.name }
        for (s in next.values.filterNotNull()) for (name in s.packs.keys) {
            if (name !in indexed && pack(name) != null) indexed += name
        }
        val distinct = HashMap<String, Long>()
        val result = ids.associateWith { id ->
            var own = 0L
            var lost = 0L
            have[id]?.packs?.forEach { (n, t) -> forEach(t) { i ->
                val k = key(n, t, i)
                val size = t[i * 5 + 4]
                val length = distinct.getOrPut(k) {
                    val path = blockFile(n, t[i * 5], t[i * 5 + 1], t[i * 5 + 2])
                    if (path.length() == size) size else 0L
                }
                if (length != size) lost += size
                if (listed[k] == 1) own += length
            } }
            val installed = have[id]?.let { s -> info(s, lost, s.packs.keys.any { it !in indexed }) }
            val pending = next[id]?.let { s ->
                val missing = s.packs.entries.sumOf { (n, t) -> missing(n, t).sumOf { t[it * 5 + 4] } }
                info(s, missing, s.packs.keys.any { it !in indexed })
            }
            AreaPins(installed, pending, own)
        }
        return Status(result, distinct.values.sum(), packs.walkTopDown().filter { it.isFile }.sumOf { it.length() })
    }

    /** Packs that finished areas keep, for drawing them while the server is out of reach. */
    fun keptPacks(): List<Kept> = kept ?: synchronized(this) {
        ids().mapNotNull { read(have(it)) }.flatMap { it.packs.keys }.distinct().mapNotNull { name ->
            pack(name)?.let { Kept(name, it.slot, it.pointer.built) }
        }.also { kept = it }
    }

    /** An unreadable pointer or index affects every map on this edition.
     * Older pins have no digest. The renderer still validates their format. */
    fun pack(name: String): TopoPacks.Pack? = runCatching {
        val text = File(packs, "$name/pack.json").boundedBytes(64 shl 10).decodeToString()
        val slot = Json.parseToJsonElement(text).jsonObject.getValue("slot").jsonPrimitive.int
        val pointer = TopoPacks.Pointer.parse(text)
        require(slot in 0..1 && pointer.url == "/topo/$name")
        val head = File(packs, "$name/head").boundedBytes(TopoPacks.MAX_HEAD)
        require(pointer.matches(head) && (pointer.headSha256 != null || legacyIndex(head)))
        TopoPacks.Pack(slot, pointer, head)
    }.getOrNull()

    private fun keep(pack: TopoPacks.Pack) {
        val d = File(packs, pack.pointer.name).apply { mkdirs() }
        fun replace(name: String, bytes: ByteArray) {
            val file = File(d, name)
            if (file.length() == bytes.size.toLong() && runCatching { file.boundedBytes(bytes.size).contentEquals(bytes) }.getOrDefault(false)) return
            disk.write(file, bytes)
            kept = null
        }
        replace("head", pack.head)
        replace("pack.json", pack.description())
    }

    private fun write(pack: String, tiles: LongArray, i: Int, bytes: ByteArray, at: Int) {
        val file = blockFile(pack, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2])
        file.parentFile!!.mkdirs()
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use { it.write(bytes, at, tiles[i * 5 + 4].toInt()); it.fd.sync() }
        if (!temp.renameTo(file)) { temp.delete(); throw IOException("could not keep a Topo block") }
    }

    /** Deletes blocks and packs no area lists, and half-written blocks. */
    private fun collect() {
        val listed = HashMap<String, HashSet<String>>()
        kept = null
        for (id in ids()) for (receipt in listOf(have(id), next(id))) {
            if (!receipt.exists()) continue
            // A lost reference is not proof a block is unused. Leave
            // cleanup until this area is repaired or deliberately removed.
            val s = read(receipt) ?: return
            s.packs.forEach { (n, t) -> val keys = listed.getOrPut(n) { HashSet() }; forEach(t) { i -> keys += "${t[i * 5]}/${t[i * 5 + 1]}_${t[i * 5 + 2]}" } }
        }
        packs.listFiles()?.forEach { p ->
            val keys = listed[p.name] ?: return@forEach run { p.deleteRecursively() }
            File(p, "b").listFiles()?.forEach { level -> level.listFiles()?.forEach { f -> if ("${level.name}/${f.name}" !in keys) f.delete() } }
        }
    }

    /** Indices of [tiles] whose block is not on disk, in file order. */
    private fun missing(pack: String, tiles: LongArray): List<Int> = (0 until tiles.size / 5)
        .filter { i -> blockFile(pack, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2]).length() != tiles[i * 5 + 4] }
        .sortedBy { tiles[it * 5 + 3] }

    private fun info(s: PinSet, missing: Long, missingIndex: Boolean = false) = SetInfo(s.packs.keys.toList(), s.packs.values.sumOf { it.size / 5 },
        s.packs.values.sumOf { t -> (0 until t.size / 5).sumOf { t[it * 5 + 4] } }, s.fetch, missing, missingIndex)

    private fun blockFile(pack: String, level: Long, tx: Long, ty: Long) = File(packs, "$pack/b/$level/${tx}_$ty")
    private fun key(pack: String, t: LongArray, i: Int) = "$pack/${t[i * 5]}/${t[i * 5 + 1]}_${t[i * 5 + 2]}"
    private inline fun forEach(t: LongArray, f: (Int) -> Unit) { for (i in 0 until t.size / 5) f(i) }
    private fun have(id: String) = File(areas, "$id.have")
    private fun next(id: String) = File(areas, "$id.next")

    private fun read(file: File): PinSet? = try { PinSet.read(file) }
        catch (_: IOException) { null }
        catch (_: IllegalArgumentException) { null }

    private fun pending(id: String): PinSet? {
        val file = next(id)
        if (!file.exists()) return null
        return read(file) ?: throw IOException("Unreadable Topo download plan")
    }

    companion object {
        /** Large enough to cut requests, small enough that a dropped connection loses little. */
        const val MAX_RANGE = 4L shl 20

        /** Runs of [missing] tiles that sit end to end in the pack file, each at most [MAX_RANGE] unless one tile is larger. */
        internal fun batches(tiles: LongArray, missing: List<Int>): List<List<Int>> {
            val out = mutableListOf<MutableList<Int>>()
            for (i in missing) {
                val run = out.lastOrNull()
                val prev = run?.last()
                val joins = prev != null && tiles[prev * 5 + 3] + tiles[prev * 5 + 4] == tiles[i * 5 + 3] &&
                    tiles[i * 5 + 3] + tiles[i * 5 + 4] - tiles[run.first() * 5 + 3] <= MAX_RANGE
                if (joins) run.add(i) else out.add(mutableListOf(i))
            }
            return out
        }
    }
}
