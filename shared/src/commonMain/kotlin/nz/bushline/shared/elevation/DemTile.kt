package nz.bushline.shared.elevation

/** North-west first. Keep Terrain-RGB integers exactly, with one code reserved
 * for missing data. Decoding to Float at lookup retains the same rounding as an
 * eager FloatArray and halves the resident size of national elevation tiles. */
class DemTile private constructor(
    val size: Int,
    private val codes: ShortArray?,
    private val encoding: DemEncoding?,
    private val heights: FloatArray?,
) {
    constructor(size: Int, heights: FloatArray) : this(size, null, null, heights) {
        require(size > 0 && heights.size.toLong() == size.toLong() * size)
    }

    fun at(column: Int, row: Int): Float {
        val i = row * size + column
        return if (codes != null) height(codes[i], encoding!!) else heights!![i]
    }

    companion object {
        // With the published encoding these 65,535 opaque values span
        // -2,000 to 4,553.4 m. Never clip other countries or future formats.
        private const val BASE = 80_000
        private const val MISSING = 65_535

        private fun height(code: Short, encoding: DemEncoding): Float {
            val n = code.toInt() and 0xffff
            return if (n == MISSING) Float.NaN else encoding.height(n + BASE).toFloat()
        }

        /** Unpremultiplied ARGB. A partial alpha may have been blended, so
         * only a fully opaque pixel is allowed to carry a height. */
        fun decode(argb: IntArray, size: Int, encoding: DemEncoding): DemTile {
            require(size > 0 && argb.size.toLong() == size.toLong() * size)
            return read(size, encoding, argb) { _, _, _ -> }
        }

        /** [rows] copies a strip into the start of one scratch buffer. It
         * must be replayable for pixels outside the compact range. */
        fun decodeRows(size: Int, encoding: DemEncoding, rows: (start: Int, count: Int, argb: IntArray) -> Unit): DemTile {
            require(size in 1..4096)
            return read(size, encoding, IntArray(size * minOf(size, 32)), rows)
        }

        private inline fun read(size: Int, encoding: DemEncoding, argb: IntArray, rows: (Int, Int, IntArray) -> Unit): DemTile {
            val codes = ShortArray(size * size)
            val strip = argb.size / size
            var start = 0
            while (start < size) {
                val count = minOf(size - start, strip)
                rows(start, count, argb)
                val offset = start * size
                for (i in 0 until count * size) {
                    val p = argb[i]
                    val n = p - (BASE or -0x1000000)
                    if (n in 0 until MISSING) codes[offset + i] = n.toShort()
                    else if (p ushr 24 != 255) codes[offset + i] = MISSING.toShort()
                    else return wide(size, encoding, argb, rows)
                }
                start += count
            }
            return DemTile(size, codes, encoding, null)
        }

        private inline fun wide(size: Int, encoding: DemEncoding, argb: IntArray, rows: (Int, Int, IntArray) -> Unit): DemTile {
            val floats = FloatArray(size * size)
            var start = 0
            while (start < size) {
                val count = minOf(size - start, argb.size / size)
                rows(start, count, argb)
                for (i in 0 until count * size) {
                    val p = argb[i]
                    floats[start * size + i] = if (p ushr 24 == 255) encoding.height(p).toFloat() else Float.NaN
                }
                start += count
            }
            return DemTile(size, floats)
        }
    }
}
