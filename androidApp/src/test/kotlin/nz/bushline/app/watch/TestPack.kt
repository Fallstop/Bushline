package nz.bushline.app.watch

import nz.bushline.app.watch.WatchLink.Companion.bytes

/** Writes grid packs with a tile here and there. */
object TestPack {
    private class Block { val tiles = arrayOfNulls<ByteArray>(16) }

    /** Every level's grid begins at page 1, 1 and is 2 pages wide and 3 high, so that a mix-up of the two shows. */
    fun of(tiles: Map<TileKey, ByteArray>, levels: IntRange = 0..7, what: String = "base", built: String = "2026-12-28"): ByteArray {
        val tables = levels.associateWith { IntArray(COLS * ROWS) }
        fun json(at: Int) = levels.joinToString(",", """{"what":"$what","built":"$built","sources":["LINZ"],"layers":[""", "]}") {
            """{"unit":${4 shl it},"x0":1,"y0":1,"cols":$COLS,"rows":$ROWS,"table":${at + (it - levels.first) * 4 * COLS * ROWS}}"""
        }
        // The addresses in the JSON have as many digits as they will, once it is padded to a round length.
        val tablesAt = 2048
        val text = json(tablesAt).padEnd(tablesAt - 20)
        val head = tablesAt + 4 * COLS * ROWS * tables.size
        var body = ByteArray(0)
        val pages = tiles.entries.groupBy { (key) -> Triple(key.level, key.x shr 7, key.y shr 7) }
        for ((page, entries) in pages) {
            val blocks = arrayOfNulls<Block>(1024)
            for ((key, tile) in entries) {
                val slot = (key.y shr 2 and 31) * 32 + (key.x shr 2 and 31)
                val block = blocks[slot] ?: Block().also { blocks[slot] = it }
                block.tiles[(key.y and 3) * 4 + (key.x and 3)] = tile
            }
            val (level, x, y) = page
            tables.getValue(level)[(y - 1) * COLS + x - 1] = head + body.size
            val coded = blocks.map { block -> block?.tiles?.let { it.fold(shorts(it.map { t -> t?.size ?: 0 })) { all, t -> all + (t ?: ByteArray(0)) } } ?: ByteArray(0) }
            body += coded.fold(shorts(coded.map { it.size })) { all, block -> all + block }
        }
        val start = bytes(head).put("BUSHGRID".toByteArray()).putInt(1).putInt(head).putInt(text.length).put(text.toByteArray())
        tables.values.forEach { table -> table.forEach(start::putInt) }
        return start.array() + body
    }

    fun headBytes(pack: ByteArray) = java.nio.ByteBuffer.wrap(pack).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12)

    private fun shorts(values: List<Int>) = bytes(2 * values.size).also { out -> values.forEach { out.putShort(it.toShort()) } }.array()

    private const val COLS = 2
    private const val ROWS = 3
}
