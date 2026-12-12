package nz.bushline.app.offline

import nz.bushline.app.download.hex
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.TileSlice
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A BTI1 page lists up to 64 consecutive Hilbert IDs within one immutable
 * archive. Retain the packed bytes. Only requested rows need a string digest. */
internal class TileInfoPage(private val archive: Blob, private val number: Long, raw: ByteArray) {
    private val data = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    private val mask: Long
    init {
        require(raw.size in HEADER..MAX_BYTES && String(raw, 0, 4, Charsets.US_ASCII) == "BTI1")
        require(number >= 0 && String(raw, 4, 64, Charsets.US_ASCII) == archive.sha256 && number == data.getLong(68))
        mask = data.getLong(76)
        require(raw.size == HEADER + mask.countOneBits() * ROW)
        for (offset in HEADER until raw.size step ROW) {
            require(TileSlice(archive, data.getLong(offset)).fits(data.getInt(offset + 8).toLong()))
        }
    }

    fun find(id: Long): Pair<Blob, TileSlice>? {
        require(id ushr 6 == number)
        val bit = 1L shl (id.toInt() and 63)
        if ((mask and bit) == 0L) return null
        val start = HEADER + (mask and (bit - 1)).countOneBits() * ROW
        val digest = data.array().copyOfRange(start + 12, start + ROW)
        return Blob(hex(digest), data.getInt(start + 8).toLong()) to TileSlice(archive, data.getLong(start))
    }

    companion object {
        const val MIME = "application/vnd.bushline.tile-info"
        const val HEADER = 84
        private const val ROW = 44
        const val MAX_BYTES = HEADER + 64 * ROW
    }
}
