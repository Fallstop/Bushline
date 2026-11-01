package nz.bushline.app.elevation

import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater

class ElevationLoadException(val reason: Reason, cause: Throwable? = null) :
    IllegalArgumentException("Elevation load failed: $reason", cause) {
    enum class Reason { MANIFEST, ENCODED_SIZE, ENCODED_HASH, GZIP, DECODED, IO }
}

internal fun reject(reason: ElevationLoadException.Reason): Nothing = throw ElevationLoadException(reason)

internal object BoundedTerrainBytes {
    fun read(input: InputStream, limit: Int, exact: Boolean): ByteArray = input.use {
        val bytes = ByteArray(limit)
        var offset = 0
        while (offset < limit) {
            val n = it.read(bytes, offset, limit - offset)
            if (n < 0) break
            if (n == 0) {
                val single = it.read()
                if (single < 0) break
                bytes[offset++] = single.toByte()
            } else offset += n
        }
        if (it.read() != -1 || (exact && offset != limit)) reject(ElevationLoadException.Reason.ENCODED_SIZE)
        if (offset == limit) bytes else bytes.copyOf(offset)
    }

    fun verify(bytes: ByteArray, sha256: String) {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (hash != sha256) reject(ElevationLoadException.Reason.ENCODED_HASH)
    }

    /** One simple gzip member only. Inflater.remaining makes ignored tails/second members detectable. */
    fun inflate(encoded: ByteArray, expected: Int): ByteArray {
        fun bad(): Nothing = reject(ElevationLoadException.Reason.GZIP)
        if (encoded.size < 18 || encoded[0] != 0x1f.toByte() || encoded[1] != 0x8b.toByte() ||
            encoded[2] != 8.toByte() || encoded[3] != 0.toByte()) bad()
        val inflater = Inflater(true)
        try {
            inflater.setInput(encoded, 10, encoded.size - 10)
            val output = ByteArray(expected)
            val overflow = ByteArray(1)
            var offset = 0
            while (!inflater.finished()) {
                val n = if (offset < expected) inflater.inflate(output, offset, expected - offset)
                    else inflater.inflate(overflow)
                if (offset == expected && n > 0) bad()
                offset += n
                if (n == 0 && !inflater.finished()) bad()
            }
            if (offset != expected || inflater.remaining != 8) bad()
            fun uint32(start: Int): Long = (0..3).fold(0L) { value, i ->
                value or ((encoded[start + i].toLong() and 255) shl (i * 8))
            }
            val trailer = encoded.size - 8
            val crc = CRC32().apply { update(output) }.value
            if (uint32(trailer) != crc || uint32(trailer + 4) != expected.toLong()) bad()
            return output
        } catch (e: java.util.zip.DataFormatException) {
            throw ElevationLoadException(ElevationLoadException.Reason.GZIP, e)
        } finally { inflater.end() }
    }
}
