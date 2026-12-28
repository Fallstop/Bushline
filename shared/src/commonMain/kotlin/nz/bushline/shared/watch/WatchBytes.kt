package nz.bushline.shared.watch

/** Little endian bytes for the watch: the twin of pebble/common/phone/bytes.ts. */
class WatchWriter {
    private var bytes = ByteArray(256)
    var size = 0
        private set

    fun u8(v: Int) = apply {
        if (size == bytes.size) bytes = bytes.copyOf(2 * size)
        bytes[size++] = v.toByte()
    }
    fun u16(v: Int) = u8(v).u8(v shr 8)
    fun i16(v: Int) = u16(v)
    fun i32(v: Int) = u16(v).u16(v shr 16)
    fun u32(v: Long) = i32(v.toInt())
    fun zigzag(v: Int) = apply {
        var left = (v shl 1 xor (v shr 31)).toUInt()
        while (left > 127u) { u8((left and 127u or 128u).toInt()); left = left shr 7 }
        u8(left.toInt())
    }
    /** At most [limit] bytes of UTF-8, cut between characters. */
    fun str8(text: String, limit: Int = 255) = apply {
        val all = text.encodeToByteArray()
        var end = minOf(limit, all.size)
        while (end in 1 until all.size && all[end].toInt() and 0xc0 == 0x80) end--
        u8(end)
        for (i in 0 until end) u8(all[i].toInt())
    }
    fun done() = bytes.copyOf(size)
}
