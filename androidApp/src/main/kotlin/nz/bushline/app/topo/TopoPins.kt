package nz.bushline.app.topo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import nz.bushline.app.download.DurableFiles
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Topo pack tiles kept for offline areas, never evicted. Each area lists its tiles in a small file: `<id>.have`
 * for what it has and `<id>.next` for a download not yet finished. A block stays on disk while any area lists
 * it. A pack's header and pointer are kept beside its blocks, so an area still draws after a newer pack appears.
 */
class TopoPins(private val dir: File, private val reserveBytes: Long = 16L shl 20, private val disk: DurableFiles = DurableFiles()) {
    /** One pack's tiles in an area, five numbers each as [TopoIndex.tilesIn] gives them. */
    class Need(val pack: TopoPacks.Pack, val tiles: LongArray)

    /** [fetch] is what was not on disk when the set was planned: the size of its download. */
    private class PinSet(val fetch: Long, val packs: Map<String, LongArray>)

    data class SetInfo(val packs: List<String>, val tiles: Int, val bytes: Long, val fetch: Long, val missing: Long) {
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
        val file = blockFile(pack, level.toLong(), tx.toLong(), ty.toLong())
        if (file.length() != length.toLong()) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size == length }
    }

    /** Bytes of [tiles] of [pack] not on disk yet. */
    fun missingBytes(pack: String, tiles: LongArray): Long {
        if (!File(packs, pack).isDirectory) return (0 until tiles.size / 5).sumOf { tiles[it * 5 + 4] }
        return missing(pack, tiles).sumOf { tiles[it * 5 + 4] }
    }

    /** Records what area [id] is to download, replacing any earlier plan; what it has stays until that finishes. */
    @Synchronized fun plan(id: String, needs: List<Need>) {
        val fetch = needs.sumOf { missingBytes(it.pack.pointer.name, it.tiles) }
        if (fetch > 0 && dir.usableSpace - fetch < reserveBytes) throw IOException("Insufficient storage")
        needs.forEach { keep(it.pack) }
        disk.write(next(id), encode(PinSet(fetch, needs.associate { it.pack.pointer.name to it.tiles })).toByteArray())
    }

    /**
     * Downloads area [id]'s planned blocks that are not on disk, adjacent ones in one range request, then makes
     * them the area's. [get] reads a byte range of a pack's URL; [check] throws to stop; [progress] gets bytes kept.
     */
    fun fetch(id: String, get: (String, LongRange) -> ByteArray, check: () -> Unit,
              kept: (pack: String, tiles: LongArray, batch: List<Int>) -> Unit = { _, _, _ -> }, progress: (Long) -> Unit) {
        val set = synchronized(this) { read(next(id)) } ?: return
        for ((name, tiles) in set.packs) {
            val url = pointer(name).url
            for (batch in batches(tiles, missing(name, tiles))) {
                check()
                val start = tiles[batch.first() * 5 + 3]
                val end = tiles[batch.last() * 5 + 3] + tiles[batch.last() * 5 + 4]
                val bytes = get(url, start until end)
                if (bytes.size.toLong() != end - start) throw IOException("Topo blocks came back short")
                synchronized(this) { for (i in batch) write(name, tiles, i, bytes, (tiles[i * 5 + 3] - start).toInt()) }
                progress(bytes.size.toLong())
                kept(name, tiles, batch)
            }
        }
        synchronized(this) {
            val now = read(next(id)) ?: return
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
            Planned(name, runCatching { File(packs, "$name/head").readBytes() }.getOrNull(), t,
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
        val distinct = HashMap<String, Long>()
        val result = ids.associateWith { id ->
            var own = 0L
            have[id]?.packs?.forEach { (n, t) -> forEach(t) { i ->
                val k = key(n, t, i)
                distinct[k] = t[i * 5 + 4]
                if (listed[k] == 1) own += t[i * 5 + 4]
            } }
            AreaPins(have[id]?.let { info(it, 0) }, next[id]?.let { s -> info(s, s.packs.entries.sumOf { (n, t) -> missing(n, t).sumOf { t[it * 5 + 4] } }) }, own)
        }
        return Status(result, distinct.values.sum(), packs.walkTopDown().filter { it.isFile }.sumOf { it.length() })
    }

    /** Packs that finished areas keep, for drawing them while the server is out of reach. */
    fun keptPacks(): List<Kept> = kept ?: synchronized(this) {
        ids().mapNotNull { read(have(it)) }.flatMap { it.packs.keys }.distinct().mapNotNull { name ->
            runCatching {
                val o = Json.parseToJsonElement(File(packs, "$name/pack.json").readText()).jsonObject
                Kept(name, o.getValue("slot").jsonPrimitive.int, TopoPacks.Pointer.parse(o.toString()).built)
            }.getOrNull()
        }.also { kept = it }
    }

    /** A kept pack, ready to draw; null if its header is not here. */
    fun pack(name: String): TopoPacks.Pack? = runCatching {
        val o = Json.parseToJsonElement(File(packs, "$name/pack.json").readText()).jsonObject
        TopoPacks.Pack(o.getValue("slot").jsonPrimitive.int, TopoPacks.Pointer.parse(o.toString()), File(packs, "$name/head").readBytes())
    }.getOrNull()

    private fun pointer(name: String) = TopoPacks.Pointer.parse(File(packs, "$name/pack.json").readText())

    private fun keep(pack: TopoPacks.Pack) {
        val d = File(packs, pack.pointer.name).apply { mkdirs() }
        if (!File(d, "head").isFile) disk.write(File(d, "head"), pack.head)
        if (!File(d, "pack.json").isFile) disk.write(File(d, "pack.json"), buildJsonObject {
            put("slot", pack.slot); put("url", pack.pointer.url); put("bytes", pack.pointer.bytes)
            pack.pointer.built?.let { put("built", it) }; pack.pointer.maxUpp?.let { put("maxUpp", it) }
        }.toString().toByteArray())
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
        ids().flatMap { listOfNotNull(read(have(it)), read(next(it))) }.forEach { s ->
            s.packs.forEach { (n, t) -> val keys = listed.getOrPut(n) { HashSet() }; forEach(t) { i -> keys += "${t[i * 5]}/${t[i * 5 + 1]}_${t[i * 5 + 2]}" } }
        }
        packs.listFiles()?.forEach { p ->
            val keys = listed[p.name] ?: return@forEach run { p.deleteRecursively() }
            File(p, "b").listFiles()?.forEach { level -> level.listFiles()?.forEach { f -> if ("${level.name}/${f.name}" !in keys) f.delete() } }
        }
        kept = null
    }

    /** Indices of [tiles] whose block is not on disk, in file order. */
    private fun missing(pack: String, tiles: LongArray): List<Int> = (0 until tiles.size / 5)
        .filter { i -> blockFile(pack, tiles[i * 5], tiles[i * 5 + 1], tiles[i * 5 + 2]).length() != tiles[i * 5 + 4] }
        .sortedBy { tiles[it * 5 + 3] }

    private fun info(s: PinSet, missing: Long) = SetInfo(s.packs.keys.toList(), s.packs.values.sumOf { it.size / 5 },
        s.packs.values.sumOf { t -> (0 until t.size / 5).sumOf { t[it * 5 + 4] } }, s.fetch, missing)

    private fun blockFile(pack: String, level: Long, tx: Long, ty: Long) = File(packs, "$pack/b/$level/${tx}_$ty")
    private fun key(pack: String, t: LongArray, i: Int) = "$pack/${t[i * 5]}/${t[i * 5 + 1]}_${t[i * 5 + 2]}"
    private inline fun forEach(t: LongArray, f: (Int) -> Unit) { for (i in 0 until t.size / 5) f(i) }
    private fun have(id: String) = File(areas, "$id.have")
    private fun next(id: String) = File(areas, "$id.next")

    private fun read(file: File): PinSet? = runCatching { decode(file.readText()) }.getOrNull()

    companion object {
        /** Large enough to cut requests, small enough that a dropped connection loses little. */
        const val MAX_RANGE = 4L shl 20
        private const val MAGIC = "bushline-topo-pins 1"

        /** Runs of [missing] tiles that sit end to end in the pack file, each at most [MAX_RANGE] unless one tile is larger. */
        internal fun batches(tiles: LongArray, missing: List<Int>): List<List<Int>> {
            val out = mutableListOf<MutableList<Int>>()
            for (i in missing) {
                val run = out.lastOrNull()
                val prev = run?.last()
                val joins = prev != null && tiles[prev * 5 + 3] + tiles[prev * 5 + 4] == tiles[i * 5 + 3] &&
                    tiles[i * 5 + 3] + tiles[i * 5 + 4] - tiles[run.first() * 5 + 3] <= MAX_RANGE
                if (joins) run!!.add(i) else out.add(mutableListOf(i))
            }
            return out
        }

        private fun encode(s: PinSet): String = buildString {
            append(MAGIC).append(' ').append(s.fetch).append('\n')
            for ((name, t) in s.packs) {
                append(name).append(' ').append(t.size / 5).append('\n')
                for (i in 0 until t.size / 5) append(t[i * 5]).append(' ').append(t[i * 5 + 1]).append(' ').append(t[i * 5 + 2]).append(' ')
                    .append(t[i * 5 + 3]).append(' ').append(t[i * 5 + 4]).append('\n')
            }
        }

        private fun decode(text: String): PinSet {
            val lines = text.lines().filter { it.isNotEmpty() }
            require(lines.first().startsWith("$MAGIC "))
            val packs = LinkedHashMap<String, LongArray>()
            var at = 1
            while (at < lines.size) {
                val (name, count) = lines[at++].split(' ').let { it[0] to it[1].toInt() }
                require(NAME.matches(name))
                packs[name] = LongArray(count * 5).also { t ->
                    for (i in 0 until count) lines[at++].split(' ').map { it.toLong() }.also { require(it.size == 5) }.forEachIndexed { k, v -> t[i * 5 + k] = v }
                }
            }
            return PinSet(lines.first().substringAfter("$MAGIC ").toLong(), packs)
        }

        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,120}")
    }
}
