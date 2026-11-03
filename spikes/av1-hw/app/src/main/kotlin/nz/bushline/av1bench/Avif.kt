package nz.bushline.av1bench

import java.nio.ByteBuffer

/** One AV1 image item: its OBU payload and the av1C record MediaCodec takes as csd-0. */
class Av1Item(val data: ByteArray, val av1c: ByteArray) {
    val profile get() = (av1c[1].toInt() ushr 5) and 7
    val monochrome get() = (av1c[2].toInt() ushr 4) and 1 == 1
    val subsampled get() = (av1c[2].toInt() ushr 3) and 1 == 1 && (av1c[2].toInt() ushr 2) and 1 == 1
    val eightBit get() = (av1c[2].toInt() ushr 6) and 1 == 0
}

/** Colour description from the nclx `colr` box; for AVIF it takes precedence over the bitstream. */
data class Nclx(val primaries: Int, val transfer: Int, val matrix: Int, val fullRange: Boolean)

class AvifImage(val width: Int, val height: Int, val color: Av1Item, val alpha: Av1Item?, val nclx: Nclx?)

/**
 * Minimal still-image AVIF parser: primary item, its `auxl` alpha item, `av1C`, `ispe` and `colr`.
 * It covers what libavif writes for Bushline tiles (single item, no grid, iloc construction method 0 or 1)
 * and rejects anything else rather than guessing.
 */
object Avif {
    private val TRANSFORMS = setOf("irot", "imir", "clap", "lsel", "a1op")
    private class Box(val type: String, val start: Int, val end: Int)

    private fun ByteBuffer.boxes(start: Int, end: Int): List<Box> {
        val out = ArrayList<Box>()
        var off = start
        while (off + 8 <= end) {
            var size = getInt(off).toLong() and 0xffffffffL
            val type = String(ByteArray(4) { get(off + 4 + it) }, Charsets.US_ASCII)
            var header = 8
            if (size == 1L) { size = getLong(off + 8); header = 16 }
            if (size == 0L) size = (end - off).toLong()
            require(size >= header && off + size <= end) { "Bad box $type" }
            out += Box(type, off + header, (off + size).toInt())
            off += size.toInt()
        }
        return out
    }

    private fun ByteBuffer.uint(off: Int, bytes: Int): Long {
        var v = 0L
        for (i in 0 until bytes) v = (v shl 8) or (get(off + i).toLong() and 0xff)
        return v
    }

    fun parse(bytes: ByteArray): AvifImage {
        val b = ByteBuffer.wrap(bytes)
        val top = b.boxes(0, bytes.size)
        val meta = top.single { it.type == "meta" }
        val inMeta = b.boxes(meta.start + 4, meta.end).associateBy { it.type }

        val pitm = inMeta.getValue("pitm")
        val primary = if (b.get(pitm.start).toInt() == 0) b.uint(pitm.start + 4, 2) else b.uint(pitm.start + 4, 4)

        // iinf: confirm the primary is an av01 item (no grids or other derived items).
        val iinf = inMeta.getValue("iinf")
        val iinfVer = b.get(iinf.start).toInt()
        val infeStart = iinf.start + 4 + if (iinfVer == 0) 2 else 4
        val types = HashMap<Long, String>()
        for (infe in b.boxes(infeStart, iinf.end).filter { it.type == "infe" }) {
            val ver = b.get(infe.start).toInt()
            require(ver >= 2) { "infe v$ver" }
            val id = if (ver == 2) b.uint(infe.start + 4, 2) else b.uint(infe.start + 4, 4)
            val typeOff = infe.start + 4 + (if (ver == 2) 2 else 4) + 2
            types[id] = String(ByteArray(4) { b.get(typeOff + it) }, Charsets.US_ASCII)
        }
        require(types[primary] == "av01") { "Primary item is ${types[primary]}" }

        // iref auxl: the item whose reference points at the primary is a candidate alpha item.
        val auxl = ArrayList<Long>()
        inMeta["iref"]?.let { iref ->
            val ver = b.get(iref.start).toInt()
            val idBytes = if (ver == 0) 2 else 4
            for (r in b.boxes(iref.start + 4, iref.end)) {
                if (r.type != "auxl") continue
                val from = b.uint(r.start, idBytes)
                val count = b.uint(r.start + idBytes, 2).toInt()
                for (i in 0 until count) if (b.uint(r.start + idBytes + 2 + i * idBytes, idBytes) == primary) auxl += from
            }
        }

        val iprp = inMeta.getValue("iprp")
        val inIprp = b.boxes(iprp.start, iprp.end)
        val props = b.boxes(inIprp.single { it.type == "ipco" }.let { it.start }, inIprp.single { it.type == "ipco" }.end)
        val assoc = HashMap<Long, List<Int>>()
        for (ipma in inIprp.filter { it.type == "ipma" }) {
            val ver = b.get(ipma.start).toInt()
            val flags = b.uint(ipma.start + 1, 3)
            var off = ipma.start + 4
            val entries = b.uint(off, 4).toInt(); off += 4
            repeat(entries) {
                val id = if (ver < 1) b.uint(off, 2).also { off += 2 } else b.uint(off, 4).also { off += 4 }
                val n = b.get(off).toInt() and 0xff; off += 1
                val list = ArrayList<Int>()
                repeat(n) {
                    val v = if (flags and 1L == 1L) b.uint(off, 2).also { off += 2 }.toInt() and 0x7fff
                    else b.uint(off, 1).also { off += 1 }.toInt() and 0x7f
                    list += v - 1
                }
                assoc[id] = list
            }
        }
        fun propsOf(id: Long) = assoc[id].orEmpty().map { props[it] }
        fun av1c(id: Long) = propsOf(id).single { it.type == "av1C" }.let { bytes.copyOfRange(it.start, it.end) }
        fun isAlpha(id: Long) = propsOf(id).any { p ->
            p.type == "auxC" && String(bytes, p.start + 4, p.end - p.start - 4, Charsets.US_ASCII).trimEnd('\u0000')
                .let { it == "urn:mpeg:mpegB:cicp:systems:auxiliary:alpha" || it == "urn:mpeg:hevc:2015:auxid:1" }
        }
        val ispe = propsOf(primary).single { it.type == "ispe" }
        val width = b.getInt(ispe.start + 4)
        val height = b.getInt(ispe.start + 8)
        val nclx = propsOf(primary).firstOrNull { it.type == "colr" && String(bytes, it.start, 4, Charsets.US_ASCII) == "nclx" }
            ?.let { Nclx(b.uint(it.start + 4, 2).toInt(), b.uint(it.start + 6, 2).toInt(), b.uint(it.start + 8, 2).toInt(), (b.get(it.start + 10).toInt() and 0x80) != 0) }

        val iloc = inMeta.getValue("iloc")
        val idat = inMeta["idat"]
        val ver = b.get(iloc.start).toInt()
        var off = iloc.start + 4
        val s1 = b.get(off).toInt() and 0xff; val s2 = b.get(off + 1).toInt() and 0xff; off += 2
        val offsetSize = s1 ushr 4; val lengthSize = s1 and 15; val baseSize = s2 ushr 4
        val indexSize = if (ver == 1 || ver == 2) s2 and 15 else 0
        val count = if (ver < 2) b.uint(off, 2).also { off += 2 } else b.uint(off, 4).also { off += 4 }
        val data = HashMap<Long, ByteArray>()
        repeat(count.toInt()) {
            val id = if (ver < 2) b.uint(off, 2).also { off += 2 } else b.uint(off, 4).also { off += 4 }
            val method = if (ver == 1 || ver == 2) (b.uint(off, 2).toInt() and 15).also { off += 2 } else 0
            off += 2 // data_reference_index
            val base = b.uint(off, baseSize); off += baseSize
            val extents = b.uint(off, 2).toInt(); off += 2
            val out = java.io.ByteArrayOutputStream()
            repeat(extents) {
                off += indexSize
                val eo = b.uint(off, offsetSize); off += offsetSize
                val el = b.uint(off, lengthSize); off += lengthSize
                val from = when (method) {
                    0 -> base + eo
                    1 -> requireNotNull(idat) { "idat missing" }.start + base + eo
                    else -> error("iloc construction method $method")
                }.toInt()
                out.write(bytes, from, el.toInt())
            }
            data[id] = out.toByteArray()
        }
        val color = Av1Item(data.getValue(primary), av1c(primary))
        val alphaId = auxl.firstOrNull { types[it] == "av01" && isAlpha(it) }
        val alpha = alphaId?.let { Av1Item(data.getValue(it), av1c(it)) }
        // Only what Bushline's encoder writes; anything else must go to the platform decoder instead.
        require(color.profile == 0 && color.eightBit && color.subsampled && !color.monochrome) { "Unsupported colour item" }
        require(propsOf(primary).none { it.type in TRANSFORMS }) { "Transformed image" }
        // The converter knows BT.601 and BT.709 only, and needs the range from nclx rather than guessing it.
        require(nclx != null && nclx.matrix in setOf(1, 6)) { "Unsupported colour description" }
        if (alpha != null && alphaId != null) {
            require(propsOf(alphaId).none { it.type in TRANSFORMS }) { "Transformed alpha" }
            require(alpha.profile == 0 && alpha.eightBit && alpha.monochrome) { "Unsupported alpha item" }
            val aIspe = propsOf(alphaId).single { it.type == "ispe" }
            require(b.getInt(aIspe.start + 4) == width && b.getInt(aIspe.start + 8) == height) { "Alpha size differs" }
        }
        return AvifImage(width, height, color, alpha, nclx)
    }
}
