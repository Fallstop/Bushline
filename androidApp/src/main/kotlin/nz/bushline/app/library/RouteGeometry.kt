package nz.bushline.app.library

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import nz.bushline.app.storage.VertexBlock
import nz.bushline.app.storage.VertexBlock.Companion.BLOCK
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.Pt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * The large part of a route is a sequence of coordinates, heights and timestamps. Record lossless
 * deltas in blocks with a bounded scratch buffer. Keep the ordinary leg serializer for the small,
 * evolving set of metadata (run names, line classes, closures, imported breaks).
 */
@OptIn(ExperimentalSerializationApi::class)
internal object RouteGeometry {
    private const val VERSION = 0x42524731 // BRG1
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Leg.serializer())

    fun write(legs: List<Leg>, stream: OutputStream) {
        val out = DataOutputStream(stream)
        val block = VertexBlock()
        out.writeInt(VERSION)
        out.writeInt(legs.size)
        for (leg in legs) {
            val points = leg.points
            out.writeInt(points.size)
            for (start in points.indices step BLOCK) {
                val n = block.pack(points, start, minOf(points.size - start, BLOCK))
                out.writeInt(n)
                out.write(block.bytes, 0, n)
            }
        }
        json.encodeToStream(serializer, legs.map { it.copy(points = emptyList()) }, stream)
    }

    fun read(stream: InputStream): List<Leg> {
        val input = DataInputStream(stream)
        require(input.readInt() == VERSION)
        val count = input.readInt().also { require(it >= 0) }
        val block = VertexBlock()
        val lines = mutableListOf<List<Pt>>()
        repeat(count) {
            val size = input.readInt().also { require(it >= 0) }
            val points = ArrayList<Pt>(minOf(size, 100_000))
            while (points.size < size) {
                val n = input.readInt().also { require(it in 1..block.bytes.size) }
                input.readFully(block.bytes, 0, n)
                block.unpack(n, minOf(size - points.size, BLOCK), points)
            }
            lines.add(points)
        }
        val legs = json.decodeFromStream(serializer, stream)
        require(legs.size == count && input.read() == -1)
        return legs.mapIndexed { i, leg -> leg.copy(points = lines[i]) }
    }
}
