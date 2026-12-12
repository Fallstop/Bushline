package nz.bushline.app.topo

import okhttp3.Response
import java.io.IOException

/** Both national packs and the walking network are read by byte range. A proxy that
 * ignores Range can still supply a header. Never consume the whole file for it or
 * accept bytes starting at zero as a block from the middle of the file. */
internal fun Response.packBytes(range: LongRange?, block: Boolean, maxPointer: Int): ByteArray {
    val limit = range?.let { it.last - it.first + 1 } ?: maxPointer.toLong()
    if (limit !in 1L..(64L shl 20) || (range != null && range.first < 0)) throw IOException("Invalid pack range")
    if (range != null) {
        if (code == 206) {
            val declared = header("Content-Range")
            if (declared != null && (!declared.startsWith("bytes ${range.first}-") ||
                    block && !declared.startsWith("bytes ${range.first}-${range.last}/"))) {
                throw IOException("Wrong pack range")
            }
        } else if (block || code != 200 || range.first != 0L) throw IOException("Expected a partial response")
    }
    val source = body?.source() ?: throw IOException("Empty response")
    if (range != null && code == 200) {
        source.request(limit)
        return source.readByteArray(minOf(limit, source.buffer.size))
    }
    if (source.request(limit + 1)) throw IOException("Pack response too large")
    if (block && source.buffer.size != limit) throw IOException("Short pack block")
    return source.readByteArray()
}
