package nz.bushline.app.download

import nz.bushline.shared.download.ObjectRef

/** Merge only adjacent, missing parts of the very same object. Schedule each
 * batch where its earliest member would have been fetched (usually coarse first).
 * The original single-tile endpoint remains usable for every member. */
internal class TileBatch(val refs: List<ObjectRef>) {
    val bytes = refs.sumOf { it.bytes }
    val first = refs.first()
}

internal fun tileBatches(refs: List<ObjectRef>, eligible: (ObjectRef) -> Boolean): List<TileBatch> {
    val jobs = arrayOfNulls<TileBatch>(refs.size)
    val pages = mutableMapOf<String, MutableList<Int>>()
    for ((index, ref) in refs.withIndex()) {
        val slice = ref.slice
        if (slice == null || !eligible(ref)) jobs[index] = TileBatch(listOf(ref))
        else pages.getOrPut(slice.archive.sha256) { mutableListOf() }.add(index)
    }
    for (group in pages.values) {
        group.sortBy { refs[it].slice!!.offset }
        var i = 0
        while (i < group.size) {
            val batch = mutableListOf<ObjectRef>()
            var at = group[i]
            val slice = refs[at].slice!!
            var end = slice.offset
            do {
                val index = group[i]
                val ref = refs[index]
                val next = ref.slice!!
                if (next.offset != end || next.archive != slice.archive || batch.size == TilePages.MAX_ROWS ||
                    (batch.isNotEmpty() && end - slice.offset + ref.bytes > TilePages.MAX_BYTES)) break
                batch.add(ref)
                end += ref.bytes
                at = minOf(at, index)
                i++
            } while (i < group.size)
            jobs[at] = TileBatch(batch)
        }
    }
    return jobs.filterNotNull()
}
