package nz.bushline.shared.gpx

import nz.bushline.shared.format.Units

/** Why a file could not be imported, in words for the person holding the phone. */
sealed class GpxProblem(val message: String) {
    class TooManyChanges(limit: Int) : GpxProblem("This file has more than ${Units.number(limit.toDouble())} changes of path type. Split the track into shorter files.")
    class TooLarge(val bytes: Long, val limit: Long) :
        GpxProblem("This file is ${Units.bytes(bytes)}. Bushline imports GPX files up to ${Units.bytes(limit)}.")

    class TooManyPoints(val limit: Int) : GpxProblem(
        "This file has more than ${Units.number(limit.toDouble())} track and route points, more than Bushline imports at once. " +
            "Split it into shorter files in the app that made it.",
    )

    /** Past one import's budget across files; [what] is e.g. "track and route points". */
    class TooManyTogether(val limit: Int, val what: String = "track and route points") : GpxProblem(
        "With the files before it, this import would pass ${Units.number(limit.toDouble())} $what. Open it on its own.",
    )

    class TooManySegments(val limit: Int) : GpxProblem(
        "This file's tracks have more than ${Units.number(limit.toDouble())} separate segments, more than Bushline imports at once. " +
            "Most apps can join a track's segments into one before exporting.",
    )

    class TooManyLines(val limit: Int) :
        GpxProblem("This file has more than ${Units.number(limit.toDouble())} tracks and routes, more than Bushline imports at once.")

    class TooManyWaypoints(val limit: Int) :
        GpxProblem("This file has more than ${Units.number(limit.toDouble())} waypoints, more than Bushline imports at once.")

    data object Dtd : GpxProblem(
        "This file declares a DTD (a <!DOCTYPE> block). GPX files never need one, and Bushline doesn't read them, for safety.",
    )

    class Truncated(val line: Int) :
        GpxProblem("The file stops part-way through, at line $line. It may not have finished downloading or copying.")

    class Malformed(val line: Int, val detail: String) : GpxProblem("This isn't valid XML: $detail, at line $line.")

    class Encoding(val name: String) :
        GpxProblem("The file's text is in the \"$name\" encoding, which Bushline doesn't read. Export it again as UTF-8.")

    class NotGpx(val format: Format) : GpxProblem(format.message)

    data object Empty : GpxProblem("There are no tracks, routes or waypoints in this file.")

    data object NoUsablePoints : GpxProblem("None of the points in this file have usable coordinates.")

    class Unreadable(val detail: String) : GpxProblem("Couldn't open the file: $detail")

    enum class Format(val message: String) {
        NOT_XML("This isn't a GPX file. GPX files are text that starts with <gpx>."),
        FIT("This is a Garmin FIT file. Export the activity as GPX from Garmin Connect or Strava, then open that."),
        ZIP("This is a zip archive (perhaps KMZ). Unpack it, or export as GPX, then open the .gpx file."),
        GZIP("This file is compressed (.gz). Unpack it first, then open the .gpx file inside."),
        KML("This is a KML file. Bushline reads GPX: most apps that make KML can export GPX too."),
        TCX("This is a TCX file. Export the activity as GPX instead."),
        HTML("This is a web page, not a GPX file. The site may have shown a page instead of downloading the file."),
        JSON("This is JSON (perhaps GeoJSON). Bushline reads GPX files."),
        OTHER_XML("This is XML, but not GPX."),
    }

    internal companion object {
        /** Recognises common non-GPX files by their first bytes, so the message can say what to do. */
        fun sniff(b: ByteArray): Format? {
            fun at(i: Int, vararg v: Int) = b.size >= i + v.size && v.indices.all { b[i + it] == v[it].toByte() }
            return when {
                at(8, '.'.code, 'F'.code, 'I'.code, 'T'.code) -> Format.FIT
                at(0, 'P'.code, 'K'.code, 3, 4) -> Format.ZIP
                at(0, 0x1F, 0x8B) -> Format.GZIP
                else -> {
                    val from = if (at(0, 0xEF, 0xBB, 0xBF)) 3 else 0
                    val first = (from until b.size).firstOrNull { b[it].toInt().toChar() !in " \t\r\n" }?.let { b[it].toInt().toChar() }
                    val head = b.decodeToString(from, minOf(b.size, from + 64)).trimStart().lowercase()
                    when {
                        first == '{' || first == '[' -> Format.JSON
                        // Checked before the scanner, which would refuse the page for its DTD.
                        head.startsWith("<!doctype html") || head.startsWith("<html") -> Format.HTML
                        else -> null
                    }
                }
            }
        }

        fun rootFormat(name: String): Format = when (name.lowercase()) {
            "kml" -> Format.KML
            "trainingcenterdatabase" -> Format.TCX
            "html" -> Format.HTML
            else -> Format.OTHER_XML
        }
    }
}

internal class GpxFailure(val problem: GpxProblem) : Exception(problem.message)

/** Brings the file's bytes to UTF-8 for the scanner, and returns where the XML starts. */
internal object TextEncoding {
    fun toUtf8(b: ByteArray): Pair<ByteArray, Int> {
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return b to 3
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return utf16(b, bigEndian = true) to 0
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return utf16(b, bigEndian = false) to 0
        val declared = declaredEncoding(b)?.lowercase()
        return when (declared) {
            null, "utf-8", "utf8", "us-ascii", "ascii" -> b to 0
            "iso-8859-1", "latin1", "latin-1", "iso8859-1", "windows-1252", "cp1252" -> windows1252(b) to 0
            else -> throw GpxFailure(GpxProblem.Encoding(declared))
        }
    }

    private fun declaredEncoding(b: ByteArray): String? {
        val head = b.decodeToString(0, minOf(b.size, 200))
        if (!head.startsWith("<?xml")) return null
        val decl = head.substringBefore("?>")
        return Regex("""encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""").find(decl)?.groupValues?.get(1)
    }

    private fun utf16(b: ByteArray, bigEndian: Boolean): ByteArray {
        val chars = CharArray((b.size - 2) / 2) { i ->
            val hi = b[2 + 2 * i].toInt() and 0xFF
            val lo = b[3 + 2 * i].toInt() and 0xFF
            (if (bigEndian) (hi shl 8) or lo else (lo shl 8) or hi).toChar()
        }
        return chars.concatToString().encodeToByteArray()
    }

    /** Latin-1 labels are read as Windows-1252, as browsers do: files labelled one are usually the other. */
    private fun windows1252(b: ByteArray): ByteArray = buildString(b.size) {
        for (x in b) {
            val v = x.toInt() and 0xFF
            append(if (v in 0x80..0x9F) CP1252[v - 0x80] else v.toChar())
        }
    }.encodeToByteArray()

    private val CP1252 = charArrayOf(
        '€', '\u0081', '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', '\u008D', 'Ž', '\u008F',
        '\u0090', '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', '\u009D', 'ž', 'Ÿ',
    )
}
