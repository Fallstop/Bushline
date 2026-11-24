package nz.bushline.shared.doc

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * A cursor over UTF-8 JSON that reads only what its caller asks for and steps over the rest. The national
 * DOC tracks file is ten megabytes, nearly all coordinates: as a String and a JSON tree it took over a
 * second of every launch and some hundreds of megabytes of garbage. Parts that are stepped over are not
 * checked beyond their brackets and quotes; the files are verified by hash before they are read.
 */
internal class JsonBytes(val b: ByteArray) {
    var i = 0

    fun fail(what: String): Nothing = throw IllegalArgumentException("Bad JSON at byte $i: $what")

    /** The next byte that is not whitespace, or -1 at the end. */
    fun peek(): Int {
        while (i < b.size && (b[i] == SPACE || b[i] == NEWLINE || b[i] == RETURN || b[i] == TAB)) i++
        return if (i < b.size) b[i].toInt() else -1
    }

    fun take(c: Char): Boolean = (peek() == c.code).also { if (it) i++ }

    fun expect(c: Char) { if (!take(c)) fail("expected $c") }

    /** Calls [member] with each key of the object here; it must read or [skip] that key's value. */
    inline fun obj(member: (String) -> Unit) {
        expect('{')
        if (take('}')) return
        do { val key = string(); expect(':'); member(key) } while (take(','))
        expect('}')
    }

    /** Calls [element] at each element of the array here; it must read or [skip] it. */
    inline fun array(element: () -> Unit) {
        expect('[')
        if (take(']')) return
        do element() while (take(','))
        expect(']')
    }

    fun string(): String {
        expect('"')
        val start = i
        var escaped = false
        // No byte of a multi-byte UTF-8 sequence is a quote or a backslash.
        while (true) {
            if (i >= b.size) fail("unterminated string")
            val c = b[i]
            if (c == QUOTE) break
            if (c == BACKSLASH) { escaped = true; i++ }
            i++
        }
        val end = i++
        return if (escaped) Json.decodeFromString(String.serializer(), b.decodeToString(start - 1, end + 1)) else b.decodeToString(start, end)
    }

    /** Steps over one value of any kind. */
    fun skip() {
        when (peek()) {
            -1 -> fail("value expected")
            '"'.code -> skipString()
            '{'.code, '['.code -> {
                var depth = 0
                do {
                    if (i >= b.size) fail("unterminated value")
                    when (b[i]) {
                        QUOTE -> { skipString(); continue }
                        OPEN_BRACE, OPEN_BRACKET -> depth++
                        CLOSE_BRACE, CLOSE_BRACKET -> depth--
                    }
                    i++
                } while (depth > 0)
            }
            else -> literal()
        }
    }

    private fun skipString() {
        i++
        while (true) {
            if (i >= b.size) fail("unterminated string")
            val c = b[i]
            if (c == QUOTE) break
            if (c == BACKSLASH) i++
            i++
        }
        i++
    }

    /** The extent of an unquoted token: a number, true, false or null. */
    private fun literal(): Int {
        val start = i
        while (i < b.size) {
            val c = b[i]
            if (c == COMMA || c == CLOSE_BRACE || c == CLOSE_BRACKET || c == SPACE || c == NEWLINE || c == RETURN || c == TAB) break
            i++
        }
        if (i == start) fail("value expected")
        return start
    }

    /** A primitive as text: a string's content, a number or boolean as written, and null for null. */
    fun text(): String? = when (peek()) {
        '"'.code -> string()
        '{'.code, '['.code -> fail("not a primitive")
        else -> { val start = literal(); if (i - start == 4 && b[start] == LOWER_N) null else b.decodeToString(start, i) }
    }

    /** [text] for a primitive; an object or array is stepped over and reads as null. */
    fun textOrSkip(): String? = when (peek()) {
        '{'.code, '['.code -> { skip(); null }
        else -> text()
    }

    fun number(): Double {
        peek()
        val start = i
        val negative = i < b.size && b[i] == MINUS
        if (negative) i++
        var mantissa = 0L
        var digits = 0
        var scale = 0
        val whole = i
        while (i < b.size && b[i] in ZERO..NINE) { mantissa = mantissa * 10 + (b[i] - ZERO); digits++; i++ }
        if (i == whole) fail("number expected")
        if (i < b.size && b[i] == DOT) {
            i++
            val fraction = i
            while (i < b.size && b[i] in ZERO..NINE) { mantissa = mantissa * 10 + (b[i] - ZERO); digits++; scale++; i++ }
            if (i == fraction) fail("digits expected")
        }
        var plain = true
        if (i < b.size && (b[i] == LOWER_E || b[i] == UPPER_E)) {
            plain = false
            i++
            if (i < b.size && (b[i] == MINUS || b[i] == PLUS)) i++
            val exponent = i
            while (i < b.size && b[i] in ZERO..NINE) i++
            if (i == exponent) fail("exponent expected")
        }
        // Fifteen digits and a power of ten up to 22 are both exact doubles, so their one division rounds
        // exactly as parsing the text does. Anything longer takes the slow, general way.
        if (plain && digits <= 15 && scale <= 22) {
            val value = mantissa.toDouble() / POWERS[scale]
            return if (negative) -value else value
        }
        return b.decodeToString(start, i).toDouble()
    }

    private companion object {
        const val SPACE = ' '.code.toByte()
        const val NEWLINE = '\n'.code.toByte()
        const val RETURN = '\r'.code.toByte()
        const val TAB = '\t'.code.toByte()
        const val QUOTE = '"'.code.toByte()
        const val BACKSLASH = '\\'.code.toByte()
        const val COMMA = ','.code.toByte()
        const val OPEN_BRACE = '{'.code.toByte()
        const val CLOSE_BRACE = '}'.code.toByte()
        const val OPEN_BRACKET = '['.code.toByte()
        const val CLOSE_BRACKET = ']'.code.toByte()
        const val MINUS = '-'.code.toByte()
        const val PLUS = '+'.code.toByte()
        const val DOT = '.'.code.toByte()
        const val ZERO = '0'.code.toByte()
        const val NINE = '9'.code.toByte()
        const val LOWER_E = 'e'.code.toByte()
        const val UPPER_E = 'E'.code.toByte()
        const val LOWER_N = 'n'.code.toByte()
        val POWERS = DoubleArray(23).also { p -> p[0] = 1.0; for (k in 1..22) p[k] = p[k - 1] * 10.0 }
    }
}
