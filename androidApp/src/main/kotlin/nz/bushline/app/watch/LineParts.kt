package nz.bushline.app.watch

import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32

/** What has arrived of the things that the phone script has over, a file for each, so that the rest can come on another day. */
class LineParts(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    /** What a part is of is in its name, so what belongs to another version of a thing is never taken for this one. */
    private fun file(gift: Gift) = File(dir, "%s%08x-%d".format(prefix(gift), gift.crc, gift.bytes))
    private fun prefix(gift: Gift) = "%d-%08x-".format(gift.kind, gift.id)

    /** How much of it is here, once any older version of it is gone. */
    @Synchronized fun length(gift: Gift): Int {
        val file = file(gift)
        dir.listFiles()?.forEach { if (it.name.startsWith(prefix(gift)) && it.name != file.name) it.delete() }
        return file.length().toInt()
    }

    /** Adds [size] of [piece] from [at] on, if it is what comes next. Returns how much is here then. Throws an IOException if the disk is full. */
    @Synchronized fun add(gift: Gift, from: Int, piece: ByteArray, at: Int): Int {
        val file = file(gift)
        val here = file.length().toInt()
        if (from != here || piece.size - at > gift.bytes - here) return here
        dir.mkdirs()
        FileOutputStream(file, true).use { it.write(piece, at, piece.size - at) }
        return here + piece.size - at
    }

    /** All of it, or null if it is not as it was sent. It is then to come anew. */
    @Synchronized fun whole(gift: Gift): ByteArray? {
        val bytes = file(gift).takeIf { it.length() == gift.bytes.toLong() }?.readBytes()
        if (bytes != null && CRC32().apply { update(bytes) }.value.toInt() == gift.crc) return bytes
        drop(gift)
        return null
    }

    @Synchronized fun drop(gift: Gift) { file(gift).delete() }

    /** Forgets what nobody has gone on with for a month. */
    @Synchronized fun sweep() { dir.listFiles()?.forEach { if (now() - it.lastModified() > MONTH_MS) it.delete() } }

    private companion object { const val MONTH_MS = 30 * 24 * 3_600_000L }
}
