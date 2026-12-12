package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import java.net.URI
import java.net.URLDecoder

/** Consume coordinates and public DOC identifiers locally. Never follow a received URL or file path. */
sealed interface GeoLink {
    data class Pin(val at: LatLon, val label: String?) : GeoLink
    data class Search(val text: String) : GeoLink
    data class Doc(val id: String, val hint: LatLon?) : GeoLink

    companion object {
        private val identifier = Regex("doc(?:-walk)?:[a-zA-Z0-9_.-]{1,128}")
        private val camera = Regex("""(\d+(?:\.\d+)?)/(-?\d+(?:\.\d+)?)/(-?\d+(?:\.\d+)?)(?:/.*)?""")

        private fun label(raw: String) = raw.map {
            if (it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069') ' ' else it
        }.joinToString("").trim().take(160).trimEnd { it.isHighSurrogate() }.ifBlank { null }

        private fun String.parameter(key: String): String? {
            val field = splitToSequence('&').firstOrNull { it.substringBefore('=').equals(key, ignoreCase = true) }
            return field?.let { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        }

        /** Geo intent, a pasted Bushline link, or an ordinary map URL containing an explicit position. */
        fun parse(raw: String): GeoLink? {
            if (raw.length > 4096) return null
            return try {
                when {
                    raw.startsWith("geo:", true) && raw.length <= 2048 -> geo(raw)
                    raw.startsWith("https://", true) || raw.startsWith("http://", true) -> web(raw)
                    else -> null
                }
            } catch (_: IllegalArgumentException) { null }
        }

        private fun geo(raw: String): GeoLink? {
            val query = raw.substringBefore('#').substringAfter('?', "").parameter("q")
            if (!query.isNullOrBlank()) {
                val clean = query.trim()
                val point = Exchange.parse(clean.substringBefore('(').trim())
                if (point != null) return Pin(point, label(clean.substringAfter('(', "").substringBeforeLast(')', "")))
                return label(clean)?.takeIf { it.any(Char::isLetter) }?.let(::Search)
            }
            return Exchange.parse(raw.substringBefore('?').substringBefore('#'))?.let { Pin(it, null) }
        }

        private fun web(raw: String): GeoLink? {
            val url = URI.create(raw)
            if (url.host.isNullOrBlank() || url.rawUserInfo != null) return null
            val hash = url.rawFragment.orEmpty()
            val id = hash.parameter("doc") ?: url.rawQuery?.parameter("doc")
            val cameraValue = hash.parameter("map")
            val at = cameraValue?.let(camera::matchEntire)?.destructured?.let { (zoom, lat, lon) ->
                if (zoom.toDouble() in 0.0..24.0 && lat.toDouble() in -85.051129..85.051129)
                    Exchange.parse("$lat,$lon")?.takeIf { it.lat == lat.toDouble() }
                else null
            }
            if (id != null) return if (identifier.matches(id)) Doc(id, at) else null
            val pin = hash.parameter("pin")
            if (pin != null) return if (pin == "1" && at != null) Pin(at, hash.parameter("label")?.let(::label)) else null
            if (cameraValue != null && at == null) return null
            return Exchange.parse(raw)?.let { Pin(it, null) }
        }

        /** The Android share sheet also sends plain coordinates and the multi-line place card. */
        fun receive(text: String): GeoLink? {
            if (text.length > 8192) return null
            val raw = text.trim()
            val lines = raw.lines().filterNot { it.isBlank() }
            if (lines.size == 1) return parse(raw) ?: Exchange.parse(raw)?.takeUnless {
                raw.contains("://") || raw.startsWith("geo:", true)
            }?.let { Pin(it, null) }
            if (lines.size !in 2..4) return null
            val link = parse(lines.last().trim()) ?: return null
            if (link is Pin && link.label == null && lines.size >= 3 && Exchange.parse(lines[1]) == link.at)
                return link.copy(label = label(lines.first()))
            return link
        }
    }
}
