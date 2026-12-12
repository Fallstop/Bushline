package nz.bushline.shared.tileapi

/**
 * Read the sorted, whitespace-free JSON the tile builders publish. The large aerial
 * index alone contains thousands of objects. Keep only the fields that survive in
 * [Cell], sharing repeated survey lists. Any other spelling or extra field falls
 * back to the general reader, including JSON escape sequences in source names.
 */
internal class PublishedCells(private val text: ByteArray) {
    private var at = 0

    private fun take(token: String): Boolean {
        if (text.size - at < token.length) return false
        for (i in token.indices) if (text[at+i].toInt() != token[i].code) return false
        at += token.length
        return true
    }

    /** Unsigned decimal, with the same overflow and leading zero rules as JSON. */
    private fun number(): Long {
        val begin = at
        var n = 0L
        while (at < text.size) {
            val digit = text[at].toInt() - '0'.code
            if (digit !in 0..9) break
            if (n > Long.MAX_VALUE / 10 || n == Long.MAX_VALUE / 10 && digit > 7) return -1
            n = n * 10 + digit
            at++
        }
        return if (at == begin || at > begin + 1 && text[begin].toInt() == '0'.code) -1 else n
    }

    private var lastList = -1
    private var lastSize = 0
    private var lastSources = emptyList<String>()

    private fun sameSources(): Boolean {
        if (lastList < 0 || text.size-at < lastSize) return false
        for (i in 0 until lastSize) if (text[at+i] != text[lastList+i]) return false
        at += lastSize
        return true
    }

    private fun sources(): List<String>? {
        if (sameSources()) return lastSources
        if (take("]")) return emptyList()
        val begin = at
        val names = mutableListOf<String>()
        do {
            if (!take("\"")) return null
            val start = at
            var unicode = false
            while (at < text.size && text[at].toInt() != '"'.code) {
                val c = text[at++].toInt()
                if (c in 0..31 || c == '\\'.code) return null
                if (c < 0) unicode = true
            }
            names.add(text.decodeToString(start, at, throwOnInvalidSequence = unicode))
            if (!take("\"")) return null
        } while (take(","))
        if (!take("]")) return null
        lastList = begin
        lastSize = at-begin
        lastSources = names
        return names
    }

    fun read(layer: Layer): List<Cell>? {
        if (!take("""{"cellZoom":${layer.cellZoom},"cells":[""")) return null
        val cells = ArrayList<Cell>(minOf(layer.count, text.size / 128))
        if (!take("]")) {
            do {
                if (!take("""{"bytes":""")) return null
                val bytes = number()
                if (!take(""","maxzoom":""")) return null
                val max = number()
                if (!take(""","minzoom":""")) return null
                val min = number()
                if (!take(",\"sha256\":\"") || at + 64 > text.size) return null
                // Blob itself requires exactly 64 lowercase ASCII hex digits.
                val sha = text.decodeToString(at, at + 64)
                at += 64
                if (!take("\",\"sourceIds\":[")) return null
                val sources = sources() ?: return null
                if (!take(""","x":""")) return null
                val x = number()
                if (!take(""","y":""")) return null
                val y = number()
                if (!take("}") || bytes < 0 || min !in 0..26 || max !in 0..26 ||
                    x !in 0..Int.MAX_VALUE || y !in 0..Int.MAX_VALUE) return null
                cells.add(Cell(x.toInt(), y.toInt(), Archive(Blob(sha, bytes), min.toInt(), max.toInt()), sources))
            } while (take(","))
            if (!take("]")) return null
        }
        if (!take(""","layer":"${layer.id}","release":"${layer.release}","schemaVersion":1}""") || at != text.size) return null
        return cells
    }
}
