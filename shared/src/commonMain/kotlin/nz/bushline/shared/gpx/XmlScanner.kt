package nz.bushline.shared.gpx

/**
 * A small pull scanner over UTF-8 XML, written for untrusted files. It never reads a DTD (one is
 * refused outright), expands only the five predefined entities and numeric references, and caps
 * nesting depth, so nothing in a file can make it grow beyond the file itself.
 */
internal class XmlScanner(private val b: ByteArray, start: Int, private val maxDepth: Int, private val maxValue: Int = 4_000) {
    enum class Event { START, END, TEXT, EOF }

    /** Local name (namespace prefix dropped) of the current START or END. */
    var name = ""
        private set

    private var pos = start
    private val open = ArrayList<String>()
    private val attrNames = ArrayList<String>()
    private val attrValues = ArrayList<String>()
    private var textFrom = 0
    private var textTo = 0
    private var cdata = false
    private var selfClosed: String? = null
    private var rootSeen = false
    private var rootClosed = false

    fun attr(local: String): String? {
        for (i in attrNames.indices) if (attrNames[i] == local) return attrValues[i]
        return null
    }

    /** Set by [text] when it stopped before the end of the current TEXT. */
    var textCut = false
        private set

    fun text(maxChars: Int): String {
        var to = minOf(textTo, textFrom + maxChars * 4)
        textCut = to < textTo
        // Never split a UTF-8 sequence: back off to the byte that starts one.
        if (textCut) while (to > textFrom && (b[to].toInt() and 0xC0) == 0x80) to--
        var raw = b.decodeToString(textFrom, to)
        // A reference cut in half would otherwise be kept as literal text; a bare '&' further back is left alone.
        if (textCut && !cdata) raw.lastIndexOf('&').takeIf { it >= raw.length - 11 && ';' !in raw.substring(it) }?.let { raw = raw.substring(0, it) }
        return (if (cdata) raw else unescape(raw)).let { if (it.length > maxChars) it.take(maxChars) else it }
    }

    fun next(): Event {
        selfClosed?.let { selfClosed = null; name = it; if (open.isEmpty()) rootClosed = true; return Event.END }
        while (true) {
            if (rootClosed) return Event.EOF
            if (pos >= b.size) {
                if (!rootSeen) fail(GpxProblem.NotGpx(GpxProblem.Format.NOT_XML))
                throw GpxFailure(GpxProblem.Truncated(line()))
            }
            if (b[pos] != LT) {
                val end = indexOf(LT_BYTES, pos).let { if (it < 0) b.size else it }
                textFrom = pos; textTo = end; cdata = false; pos = end
                if (open.isEmpty()) { if (!blank(textFrom, textTo)) fail(GpxProblem.NotGpx(GpxProblem.Format.NOT_XML)); continue }
                return Event.TEXT
            }
            when {
                at("<?") -> pos = after("?>")
                at("<!--") -> pos = after("-->")
                at("<![CDATA[") -> {
                    if (open.isEmpty()) malformed("character data outside the root element")
                    textFrom = pos + 9
                    pos = after("]]>")
                    textTo = pos - 3; cdata = true
                    return Event.TEXT
                }
                at("<!DOCTYPE") || at("<!doctype") -> fail(GpxProblem.Dtd)
                at("<!") -> malformed("an unexpected <! declaration")
                at("</") -> return end()
                else -> return start()
            }
        }
    }

    private fun start(): Event {
        pos++
        val qname = readName()
        attrNames.clear(); attrValues.clear()
        while (true) {
            skipSpace()
            if (pos >= b.size) throw GpxFailure(GpxProblem.Truncated(line()))
            when (b[pos]) {
                GT -> { pos++; break }
                SLASH -> {
                    pos++
                    if (pos >= b.size || b[pos] != GT) malformed("a broken self-closing tag <${short(qname)}/>")
                    pos++
                    selfClosed = local(qname)
                    break
                }
                else -> readAttribute()
            }
        }
        if (open.size >= maxDepth) malformed("elements nested deeper than $maxDepth levels")
        rootSeen = true
        if (selfClosed == null) open += qname
        name = local(qname)
        return Event.START
    }

    private fun end(): Event {
        pos += 2
        val qname = readName()
        skipSpace()
        if (pos >= b.size) throw GpxFailure(GpxProblem.Truncated(line()))
        if (b[pos] != GT) malformed("a broken closing tag </${short(qname)}>")
        pos++
        val expected = open.lastOrNull() ?: malformed("</${short(qname)}> with nothing open")
        if (expected != qname) malformed("</${short(qname)}> where </${short(expected)}> was expected")
        open.removeAt(open.lastIndex)
        if (open.isEmpty()) rootClosed = true
        name = local(qname)
        return Event.END
    }

    private fun readAttribute() {
        val qname = readName()
        skipSpace()
        if (pos >= b.size || b[pos] != EQ) malformed("attribute ${short(qname)} without a value")
        pos++
        skipSpace()
        if (pos >= b.size) throw GpxFailure(GpxProblem.Truncated(line()))
        val quote = b[pos]
        if (quote != QUOT && quote != APOS) malformed("attribute ${short(qname)} without quotes")
        val from = ++pos
        while (pos < b.size && b[pos] != quote) { if (b[pos] == LT) malformed("'<' inside attribute ${short(qname)}"); pos++ }
        if (pos >= b.size) throw GpxFailure(GpxProblem.Truncated(line()))
        attrNames += local(qname)
        // Attributes the reader keeps (creator) reach the screen, so they are bounded like text.
        val to = minOf(pos, from + maxValue * 4)
        attrValues += unescape(b.decodeToString(from, to)).let { if (to < pos || it.length > maxValue) it.take(maxValue - 1) + "…" else it }
        pos++
    }

    private fun readName(): String {
        val from = pos
        while (pos < b.size && isNameByte(b[pos])) pos++
        if (pos == from) { if (pos >= b.size) throw GpxFailure(GpxProblem.Truncated(line())); malformed("a tag without a name") }
        return b.decodeToString(from, pos)
    }

    private fun isNameByte(c: Byte): Boolean =
        c < 0 || (c >= 'a'.code.toByte() && c <= 'z'.code.toByte()) || (c >= 'A'.code.toByte() && c <= 'Z'.code.toByte()) ||
            (c >= '0'.code.toByte() && c <= '9'.code.toByte()) || c == '-'.code.toByte() || c == '_'.code.toByte() ||
            c == '.'.code.toByte() || c == ':'.code.toByte()

    private fun local(q: String) = q.substringAfterLast(':')
    private fun short(name: String) = if (name.length > 40) name.take(39) + "…" else name
    private fun skipSpace() { while (pos < b.size && isSpace(b[pos])) pos++ }
    private fun isSpace(c: Byte) = c == ' '.code.toByte() || c == '\n'.code.toByte() || c == '\r'.code.toByte() || c == '\t'.code.toByte()
    private fun blank(from: Int, to: Int): Boolean { for (i in from until to) if (!isSpace(b[i])) return false; return true }

    private fun at(s: String): Boolean {
        if (pos + s.length > b.size) return false
        for (i in s.indices) if (b[pos + i] != s[i].code.toByte()) return false
        return true
    }

    /** Index just past the next [s]; a file that ends first was cut short. */
    private fun after(s: String): Int {
        val i = indexOf(s.encodeToByteArray(), pos + 1)
        if (i < 0) throw GpxFailure(GpxProblem.Truncated(line()))
        return i + s.length
    }

    private fun indexOf(p: ByteArray, from: Int): Int {
        var i = from
        val last = b.size - p.size
        outer@ while (i <= last) {
            for (j in p.indices) if (b[i + j] != p[j]) { i++; continue@outer }
            return i
        }
        return -1
    }

    private fun line(): Int { var n = 1; for (i in 0 until minOf(pos, b.size)) if (b[i] == '\n'.code.toByte()) n++; return n }
    private fun malformed(detail: String): Nothing = fail(GpxProblem.Malformed(line(), detail))
    private fun fail(p: GpxProblem): Nothing = throw GpxFailure(p)

    companion object {
        private const val LT = '<'.code.toByte()
        private const val GT = '>'.code.toByte()
        private const val SLASH = '/'.code.toByte()
        private const val EQ = '='.code.toByte()
        private const val QUOT = '"'.code.toByte()
        private const val APOS = '\''.code.toByte()
        private val LT_BYTES = byteArrayOf(LT)

        /** Predefined and numeric references only; anything else is left as written, never looked up. */
        fun unescape(s: String): String {
            if ('&' !in s) return s
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                val semi = if (c == '&') (i + 2..minOf(i + 10, s.length - 1)).firstOrNull { s[it] == ';' } else null
                val code = semi?.let { reference(s.substring(i + 1, it)) }
                if (code == null) { out.append(c); i++; continue }
                if (code < 0x10000) out.append(code.toChar()) else {
                    val v = code - 0x10000
                    out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
                }
                i = semi + 1
            }
            return out.toString()
        }

        private fun reference(r: String): Int? = when {
            r == "lt" -> '<'.code
            r == "gt" -> '>'.code
            r == "amp" -> '&'.code
            r == "quot" -> '"'.code
            r == "apos" -> '\''.code
            r.startsWith("#x") || r.startsWith("#X") -> r.drop(2).toIntOrNull(16)
            r.startsWith("#") -> r.drop(1).toIntOrNull()
            else -> null
        }?.takeIf { it == 0x9 || it == 0xA || it == 0xD || it in 0x20..0xD7FF || it in 0xE000..0xFFFD || it in 0x10000..0x10FFFF }
    }
}
