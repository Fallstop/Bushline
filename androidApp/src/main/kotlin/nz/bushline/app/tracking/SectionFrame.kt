package nz.bushline.app.tracking

import nz.bushline.app.storage.VertexBlock
import nz.bushline.app.storage.VertexBlock.Companion.BLOCK
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SectionMark
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.tracking.TrackVertex
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * A self-contained START for long Follow sessions. Retain the evolving policies and section
 * metadata as JSON. The coordinate blocks use the same lossless predictors as the Library.
 * Finished walks only need the clocks, so their reader can step over the planned line after CRC.
 */
internal object SectionFrame {
    private const val MAGIC = 0x42534331 // BSC1
    const val POINT_BUDGET = 160 * 1024
    private const val METADATA = 64 * 1024 + POINT_BUDGET
    private const val MARK_BYTES = 17
    // Even two escaped doubles and one mark per point fit the 4 MiB frame, with room for
    // metadata, lengths and block framing. Allow some extra vertices for densifying GPX steps.
    const val MAX_VERTICES = 112_000

    fun encode(record: SessionRecord): ByteArray? {
        val section = record.section ?: return null
        val points = section.vertices
        val marks = section.marks
        if (record.kind != RecordKind.START || points.size !in 129..MAX_VERTICES ||
            marks.size >= points.size || points.any { it.elevation != null }
        ) return null
        val metadata = SessionCodec.encode(record.copy(section = section.copy(
            vertices = emptyList(), marks = emptyList(),
        ))).toByteArray()
        if (metadata.size > METADATA) return null

        val bytes = ByteArrayOutputStream(16 + metadata.size + MARK_BYTES * marks.size + 4 * points.size)
        val out = DataOutputStream(bytes)
        out.writeInt(MAGIC)
        out.writeInt(metadata.size)
        out.write(metadata)
        out.writeInt(points.size)
        out.writeInt(marks.size)
        for (mark in marks) {
            out.writeDouble(mark.start)
            out.writeDouble(mark.end)
            out.writeByte((if (mark.straight) 1 else 0) or (if (mark.closed) 2 else 0))
        }
        val block = VertexBlock()
        for (start in points.indices step BLOCK) {
            val size = block.packSection(points, start, minOf(BLOCK, points.size - start))
            out.writeInt(size)
            out.write(block.bytes, 0, size)
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray, size: Int, includeSection: Boolean): SessionRecord {
        val input = ByteBuffer.wrap(bytes, 0, size)
        check(input.int == MAGIC)
        val length = input.int
        check(length in 1..minOf(input.remaining(), METADATA))
        val header = SessionCodec.decode(String(bytes, input.position(), length, Charsets.UTF_8))
        input.position(input.position() + length)
        val section = checkNotNull(header.section)
        check(header.kind == RecordKind.START && section.vertices.isEmpty() && section.marks.isEmpty())
        val count = input.int.also { check(it in 129..MAX_VERTICES) }
        val marked = input.int.also { check(it in 0 until count) }
        val marks = if (includeSection) List(marked) {
            val start = input.double
            val end = input.double
            val flags = input.get().toInt()
            check(flags in 0..3)
            SectionMark(start, end, flags and 1 != 0, flags and 2 != 0)
        } else {
            input.position(input.position() + marked * MARK_BYTES)
            emptyList()
        }
        val points = ArrayList<TrackVertex>(if (includeSection) count else 0)
        val block = if (includeSection) VertexBlock() else null
        for (start in 0 until count step BLOCK) {
            val n = minOf(BLOCK, count - start)
            val bytesInBlock = input.int
            check(bytesInBlock in 2 * n..18 * n)
            if (block == null) input.position(input.position() + bytesInBlock)
            else {
                input.get(block.bytes, 0, bytesInBlock)
                block.unpackSection(bytesInBlock, n, points)
            }
        }
        check(!input.hasRemaining())
        return header.copy(section = if (includeSection) section.copy(vertices = points, marks = marks) else null)
    }
}
