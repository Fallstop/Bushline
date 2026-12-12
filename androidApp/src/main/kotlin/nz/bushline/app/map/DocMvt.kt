package nz.bushline.app.map

/** Small protobuf writer for the two shapes DOC uses. All length prefixes use canonical varints. */
private class Bytes(initial: Int = 256) {
    private var data = ByteArray(initial)
    var size = 0
        private set

    fun clear() { size = 0 }
    fun bytes() = data.copyOf(size)
    private fun room(n: Int) {
        if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
    }

    fun uint(value: Int) {
        room(5)
        var n = value
        while (n >= 128) {
            data[size++] = (n or 128).toByte()
            n = n ushr 7
        }
        data[size++] = n.toByte()
    }

    fun delta(n: Int) = uint((n shl 1) xor (n shr 31))

    fun string(field: Int, value: String) {
        val raw = value.encodeToByteArray()
        uint(field * 8 + 2)
        uint(raw.size)
        room(raw.size)
        raw.copyInto(data, size)
        size += raw.size
    }

    fun field(field: Int, value: Bytes) {
        uint(field * 8 + 2)
        uint(value.size)
        room(value.size)
        value.data.copyInto(data, size, 0, value.size)
        size += value.size
    }
}

/** One MVT v2 layer. Geometry is clipped in tile units before delta coding. */
internal class DocMvt(name: String, private val points: Boolean) {
    private val layer = Bytes()
    private val geometry = Bytes()
    private val feature = Bytes()
    private val tags = Bytes(16)
    private var values = 0
    private var lastX = 0
    private var lastY = 0
    private var line = IntArray(128)
    private var n = 0

    init {
        layer.string(1, name)
        layer.uint(15 * 8); layer.uint(2)
        layer.uint(5 * 8); layer.uint(EXTENT)
        layer.string(3, "assetId")
        layer.string(3, "name")
        if (!points) {
            layer.string(3, "class")
            layer.string(3, "closed")
            value("walk")
            value("tramp")
            value("route")
            feature.clear()
            feature.uint(7 * 8); feature.uint(1)
            layer.field(4, feature)
            values++
        }
    }

    private fun value(s: String): Int {
        feature.clear()
        feature.string(1, s)
        layer.field(4, feature)
        return values++
    }

    fun point(x: Int, y: Int) {
        geometry.uint(9) // MoveTo 1
        geometry.delta(x)
        geometry.delta(y)
    }

    private fun append(x: Int, y: Int) {
        if (n == line.size) line = line.copyOf(n * 2)
        line[n++] = x
        line[n++] = y
    }

    private fun flush() {
        if (n < 4) return
        geometry.uint(9)
        geometry.delta(line[0] - lastX)
        geometry.delta(line[1] - lastY)
        geometry.uint((n / 2 - 1) * 8 + 2) // LineTo n
        var i = 2
        while (i < n) {
            geometry.delta(line[i] - line[i-2])
            geometry.delta(line[i+1] - line[i-1])
            i += 2
        }
        lastX = line[n-2]
        lastY = line[n-1]
        n = 0
    }

    private fun segment(ax: Int, ay: Int, bx: Int, by: Int) {
        if (ax == bx && ay == by) return
        if (n != 0 && (line[n-2] != ax || line[n-1] != ay)) flush()
        if (n == 0) append(ax, ay)
        append(bx, by)
    }

    /**
     * Slab intersection against the tile plus a gutter for labels and joins. Both ends can be outside.
     * Leave the much more common complete segments in integer coordinates.
     */
    fun edge(ax: Int, ay: Int, bx: Int, by: Int) {
        if (ax < LOW && bx < LOW || ay < LOW && by < LOW || ax > HIGH && bx > HIGH || ay > HIGH && by > HIGH) return
        if (ax in LOW..HIGH && bx in LOW..HIGH && ay in LOW..HIGH && by in LOW..HIGH) {
            segment(ax, ay, bx, by)
            return
        }
        val dx = (bx - ax).toDouble()
        val dy = (by - ay).toDouble()
        var from = 0.0
        var to = 1.0
        if (dx != 0.0) {
            val a = (LOW - ax) / dx
            val b = (HIGH - ax) / dx
            from = maxOf(from, minOf(a,b))
            to = minOf(to, maxOf(a,b))
        }
        if (dy != 0.0) {
            val a = (LOW - ay) / dy
            val b = (HIGH - ay) / dy
            from = maxOf(from, minOf(a,b))
            to = minOf(to, maxOf(a,b))
        }
        if (from < to) segment(
            Math.round(ax + from * dx).toInt(), Math.round(ay + from * dy).toInt(),
            Math.round(ax + to * dx).toInt(), Math.round(ay + to * dy).toInt(),
        )
    }

    fun finish(assetId: String, name: String, category: Int, closed: Boolean) {
        flush()
        if (geometry.size == 0) return
        tags.clear()
        tags.uint(0); tags.uint(value(assetId))
        tags.uint(1); tags.uint(value(name))
        if (!points) {
            tags.uint(2); tags.uint(category)
            if (closed) { tags.uint(3); tags.uint(3) }
        }
        feature.clear()
        feature.field(2, tags)
        feature.uint(3 * 8); feature.uint(if (points) 1 else 2)
        feature.field(4, geometry)
        layer.field(2, feature)
        geometry.clear()
        lastY = 0
        lastX = 0
    }

    fun tile(): ByteArray = Bytes(layer.size + 8).apply { field(3, layer) }.bytes()

    companion object {
        const val EXTENT = 8192
        const val GUTTER = EXTENT / 4
        private const val LOW = -GUTTER
        private const val HIGH = EXTENT + GUTTER
    }
}
