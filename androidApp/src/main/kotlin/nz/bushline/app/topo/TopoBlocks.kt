package nz.bushline.app.topo

import nz.bushline.app.download.boundedBytes
import java.io.File
import java.io.IOException

/** Both a pre-trip check and keeping a recently drawn map need to know that
 * a compressed block is readable. Use the renderer's actual decoder. Amortise
 * reading the header, cap memory and allow cancellation between batches. */
internal class TopoBlocks(
    private val head: ByteArray,
    private val validate: (ByteArray, Array<ByteArray>) -> Long,
    private val result: (index: Int, file: File, bytes: ByteArray, ok: Boolean) -> Unit,
) {
    private val blocks = ArrayList<ByteArray>(32)
    private val files = ArrayList<File>(32)
    private val indices = IntArray(32)
    private var total = 0L

    fun add(index: Int, file: File, size: Long, disposable: Boolean = false) {
        if (size !in 1..64L * 1024 * 1024) throw IOException("Unreasonable Topo block")
        if (blocks.size == indices.size || total + size > 2L * 1024 * 1024) flush()
        val bytes = try { file.boundedBytes(size.toInt()) } catch (e: java.io.FileNotFoundException) {
            if (disposable) return else throw e
        }
        if (bytes.size.toLong() != size) throw IOException("Topo block changed")
        indices[blocks.size] = index
        blocks.add(bytes)
        files.add(file)
        total += size
    }

    fun flush() {
        if (blocks.isEmpty()) return
        val bad = validate(head, blocks.toTypedArray())
        if (bad < 0L) throw IOException("Could not verify Topo blocks")
        for (i in blocks.indices) result(indices[i], files[i], blocks[i], bad and (1L shl i) == 0L)
        blocks.clear()
        files.clear()
        total = 0L
    }
}
