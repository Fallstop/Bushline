package nz.bushline.app.topo

import nz.bushline.app.download.boundedBytes
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** Durable list of blocks kept by one area. Both installed copies and
 * interrupted downloads may still use the original text format. */
internal class PinSet(val fetch: Long, val packs: Map<String, LongArray>) {
    init {
        require(packs.size in 1..2)
        var total = 0L
        var remaining = MAX_TILES
        for ((name, t) in packs) {
            require(NAME.matches(name) && t.size % 5 == 0 && t.size / 5 <= remaining)
            remaining -= t.size / 5
            for (i in t.indices step 5) {
                val size = t[i + 4]
                require(t[i] in 0..8 && t[i + 1].toInt().toLong() == t[i + 1] && t[i + 2].toInt().toLong() == t[i + 2])
                require(size in 1..TopoPacks.MAX_BLOCK.toLong() && t[i + 3] in 0..Long.MAX_VALUE - size)
                total += size
            }
        }
        require(total > 0 && fetch in 0..total)
    }

    /** BPN2 follows the Topo pack's unsigned varints and zigzag coordinates.
     * A zero address continues from the previous end. Other addresses are
     * offset + 1. SHA-256 covers the entire record including pack names:
     * a changed coordinate must never give GC permission to unlink a block. */
    fun bytes(): ByteArray {
        val out = ByteArrayOutputStream(128 + packs.values.sumOf { it.size * 2 })
        fun uint(value: Long) {
            var n = value
            while (n >= 128) {
                out.write(n.toInt() or 128)
                n = n ushr 7
            }
            out.write(n.toInt())
        }
        fun signed(n: Long) = uint((n shl 1) xor (n shr 63))
        out.write(MAGIC)
        uint(fetch)
        uint(packs.size.toLong())
        for ((name, t) in packs) {
            uint(name.length.toLong())
            out.write(name.encodeToByteArray())
            uint(t.size / 5L)
            var end = 0L
            for (i in t.indices step 5) {
                uint(t[i])
                signed(t[i + 1])
                signed(t[i + 2])
                uint(if (t[i + 3] == end) 0L else t[i + 3] + 1)
                uint(t[i + 4])
                end = t[i + 3] + t[i + 4]
            }
        }
        val body = out.toByteArray()
        return body + MessageDigest.getInstance("SHA-256").digest(body)
    }

    companion object {
        private val MAGIC = "BPN2".encodeToByteArray()
        private const val LEGACY = "bushline-topo-pins 1 "
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,120}")
        // The current national pair totals under 25,000 blocks. Bound
        // both input and expansion before trusting a damaged count.
        private const val MAX_TILES = 262_144
        private const val MAX_BYTES = 16 shl 20

        fun read(file: File): PinSet {
            val raw = file.boundedBytes(MAX_BYTES)
            if (raw.firstOrNull() == 'b'.code.toByte()) return legacy(raw.decodeToString(throwOnInvalidSequence = true))
            val limit = raw.size - 32
            require(limit > MAGIC.size && MAGIC.indices.all { raw[it] == MAGIC[it] })
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(raw, 0, limit)
            require(digest.digest().contentEquals(raw.copyOfRange(limit, raw.size)))
            var at = MAGIC.size
            fun uint(): Long {
                var n = 0L
                for (shift in 0..56 step 7) {
                    require(at < limit)
                    val b = raw[at++].toInt()
                    n = n or ((b and 127).toLong() shl shift)
                    if (b >= 0) return n
                }
                throw IllegalArgumentException("Oversized Topo receipt number")
            }
            fun signed(): Long {
                val n = uint()
                return (n ushr 1) xor -(n and 1L)
            }
            val fetch = uint()
            val packs = LinkedHashMap<String, LongArray>()
            var remaining = MAX_TILES
            val count = uint()
            require(count in 1..2)
            repeat(count.toInt()) {
                val length = uint()
                require(length in 1..121 && length <= limit - at)
                val name = raw.decodeToString(at, at + length.toInt(), throwOnInvalidSequence = true)
                at += length.toInt()
                require(name !in packs)
                val records = uint()
                require(records <= remaining && records <= (limit - at) / 5)
                remaining -= records.toInt()
                val t = LongArray(records.toInt() * 5)
                var end = 0L
                for (i in t.indices step 5) {
                    t[i] = uint()
                    t[i + 1] = signed()
                    t[i + 2] = signed()
                    val address = uint()
                    t[i + 3] = if (address == 0L) end else address - 1L
                    t[i + 4] = uint()
                    end = t[i + 3] + t[i + 4]
                }
                packs[name] = t
            }
            require(at == limit)
            return PinSet(fetch, packs)
        }

        private fun legacy(text: String): PinSet {
            require(text.startsWith(LEGACY))
            var at = LEGACY.length
            fun number(end: Char): Long {
                val to = text.indexOf(end, at)
                require(to - at in 1..19)
                return java.lang.Long.parseLong(text, at, to, 10).also { at = to + 1 }
            }
            val fetch = number('\n')
            val packs = LinkedHashMap<String, LongArray>()
            var remaining = MAX_TILES
            while (at < text.length) {
                val end = text.indexOf(' ', at)
                require(end - at in 1..121 && packs.size < 2)
                val name = text.substring(at, end)
                require(name !in packs)
                at = end + 1
                val records = number('\n')
                require(records in 0..remaining.toLong() && records <= (text.length - at) / 10)
                remaining -= records.toInt()
                packs[name] = LongArray(records.toInt() * 5) { i -> number(if (i % 5 == 4) '\n' else ' ') }
            }
            return PinSet(fetch, packs)
        }
    }
}
