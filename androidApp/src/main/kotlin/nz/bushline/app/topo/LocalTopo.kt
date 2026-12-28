package nz.bushline.app.topo

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import nz.bushline.app.download.boundedBytes

/**
 * The Topo50 on this phone, for whoever draws without the map on screen. [TopoPacks.packs] is the one edition that the
 * map shows, chosen by where it looks. Here is every edition, and nothing here moves that choice or asks the network.
 */
class LocalTopo(private val packs: TopoPacks, private val pins: TopoPins) {
    /** [kept]: an offline area has it, so it is more than what the cache happens to hold. */
    class Edition(val pack: TopoPacks.Pack, val kept: Boolean) {
        val name get() = pack.pointer.name
    }

    /** Emits at once, and whenever [editions] may have changed. */
    val changes: Flow<Unit> = combine(packs.latest, packs.packs, packs.keptChanges) { _, _, _ -> }

    /** The editions this phone may have ground of, the newest first. Reads the disk. */
    fun editions(): List<Edition> {
        val kept = pins.keptPacks().filter { it.slot == TopoNative.MAIN }.map { it.name }
        val live = (packs.latest.value + packs.packs.value).filter { it.slot == TopoNative.MAIN }
        val saved = (kept - live.map { it.pointer.name }.toSet()).mapNotNull(pins::pack)
        return (live + saved).distinctBy { it.pointer.name }.map { Edition(it, it.pointer.name in kept) }
            .sortedWith(compareByDescending<Edition> { it.pack.pointer.built.orEmpty() }.thenByDescending { it.name })
    }

    /** Whether the block of [pack]'s level 0 tile is here. */
    fun has(pack: String, tx: Int, ty: Int) = pins.file(pack, 0, tx, ty).isFile || packs.cached(pack, 0, tx, ty).isFile

    /** That block, from an area or else from the cache, or null if neither has it. */
    fun block(pack: String, tx: Int, ty: Int): ByteArray? = runCatching {
        val kept = pins.file(pack, 0, tx, ty)
        if (kept.isFile) return kept.boundedBytes(TopoPacks.MAX_BLOCK)
        packs.cached(pack, 0, tx, ty).run { boundedBytes(TopoPacks.MAX_BLOCK).also { packs.touch(this) } }
    }.getOrNull()

    /** The renderer could not read [bytes], so they go from the disk, and an area that had them can be repaired. */
    fun reject(pack: String, tx: Int, ty: Int, bytes: ByteArray) = packs.reject(pack, 0, tx, ty, bytes)
}
