package nz.bushline.app.tileapi

import nz.bushline.app.download.hex
import nz.bushline.shared.tileapi.Blob
import nz.bushline.shared.tileapi.DATASET_CONTENT_LIMIT
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Verified, seekable local copy of one dataset file. The guide's byte ranges are always offsets
 * in the original UTF-8. A page inflates just the blocks it intersects, even late in a long file.
 *
 * BSZ1, raw length, independent zlib streams, big-endian start offsets including a final sentinel,
 * then SHA-256(expected content id || preceding bytes). Verify the original bytes on install and
 * bind the local integrity check to their id. Keep reading pre-BSZ1 GeoJSON in place.
 */
internal object DatasetBlocks {
    const val EXTENSION = "bsz"
    const val BLOCK = 64 * 1024
    private const val MAGIC = 0x42535A31
    private const val DIGEST = 32

    private fun checksum(content: Blob) = MessageDigest.getInstance("SHA-256").apply {
        update(content.sha256.encodeToByteArray())
    }

    fun write(file: File, content: Blob, input: InputStream) {
        require(content.bytes in 1..DATASET_CONTENT_LIMIT)
        val original = MessageDigest.getInstance("SHA-256")
        val integrity = checksum(content)
        val n = content.bytes.toInt()
        val offsets = IntArray((n + BLOCK - 1) / BLOCK + 1)
        val plain = ByteArray(BLOCK)
        val packed = ByteArray(BLOCK + 1024)
        val source = DataInputStream(input)
        val compressor = Deflater(5)
        try {
            FileOutputStream(file).use { raw ->
                val out = DataOutputStream(DigestOutputStream(raw.buffered(BLOCK), integrity))
                out.writeInt(MAGIC)
                out.writeInt(n)
                for (i in 0 until offsets.lastIndex) {
                    val len = minOf(BLOCK, n - i * BLOCK)
                    source.readFully(plain, 0, len)
                    original.update(plain, 0, len)
                    offsets[i] = out.size()
                    compressor.reset()
                    compressor.setInput(plain, 0, len)
                    compressor.finish()
                    val size = compressor.deflate(packed)
                    check(compressor.finished())
                    out.write(packed, 0, size)
                }
                require(source.read() == -1 && hex(original.digest()) == content.sha256) { "Dataset content mismatch" }
                offsets[offsets.lastIndex] = out.size()
                for (offset in offsets) out.writeInt(offset)
                out.flush()
                raw.write(integrity.digest())
                raw.fd.sync()
            }
        } finally {
            compressor.end()
        }
    }

    fun verified(file: File, content: Blob): Boolean {
        if (!file.isFile) return false
        val digest = checksum(content)
        file.inputStream().use { raw ->
            val length = raw.channel.size()
            if (length !in (DIGEST + 16L)..(content.bytes * 2 + 1024)) return false
            val input = DataInputStream(raw)
            val buffer = ByteArray(BLOCK)
            var left = (length - DIGEST).toInt()
            while (left > 0) {
                val n = minOf(left, BLOCK)
                input.readFully(buffer, 0, n)
                digest.update(buffer, 0, n)
                left -= n
            }
            return digest.digest().contentEquals(ByteArray(DIGEST).also(input::readFully))
        }
    }

    fun read(file: File, start: Int = 0, end: Int? = null): ByteArray {
        if (file.extension != EXTENSION && start == 0 && end == null) return file.readBytes()
        RandomAccessFile(file, "r").use { data ->
            if (file.extension != EXTENSION) {
                data.seek(start.toLong())
                return ByteArray((end ?: data.length().toInt()) - start).also(data::readFully)
            }
            if (data.readInt() != MAGIC) throw IOException("Unknown dataset block format")
            val size = data.readInt()
            val until = end ?: size
            if (size.toLong() !in 1..DATASET_CONTENT_LIMIT || start !in 0..until || until > size)
                throw IOException("Invalid dataset range")
            val result = ByteArray(until - start)
            if (until == start) return result
            val directory = data.length() - DIGEST - 4L * (((size + BLOCK - 1) / BLOCK) + 1)
            val first = start / BLOCK
            val count = (until - 1) / BLOCK - first + 1
            data.seek(directory + first * 4L)
            val offsets = IntArray(count + 1) { data.readInt() }
            data.seek(offsets.first().toLong())
            val inflater = Inflater()
            try {
                val packed = ByteArray(BLOCK + 1024)
                val partial = if (start == 0 && until == size) null else ByteArray(BLOCK)
                for (i in 0 until count) {
                    val at = (first + i) * BLOCK
                    val length = minOf(size - at, BLOCK)
                    val n = offsets[i + 1] - offsets[i]
                    if (n !in 1..packed.size || offsets[i + 1] > directory) throw IOException("Invalid dataset directory")
                    data.readFully(packed, 0, n)
                    inflater.reset()
                    inflater.setInput(packed, 0, n)
                    val decoded = inflater.inflate(partial ?: result, if (partial == null) at else 0, length)
                    if (decoded != length || !inflater.finished()) throw IOException("Incomplete dataset block")
                    if (partial != null) {
                        val from = maxOf(start, at)
                        partial.copyInto(result, from - start, from - at, minOf(until - at, length))
                    }
                }
            } catch (e: DataFormatException) {
                throw IOException("Damaged dataset block", e)
            } finally {
                inflater.end()
            }
            return result
        }
    }
}
