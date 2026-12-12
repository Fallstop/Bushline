package nz.bushline.app.share

import java.io.File
import java.io.IOException
import java.util.UUID

/** Give each chooser a stable URI. A second export mustn't change a file another app is reading. */
internal class GpxFiles(private val root: File) {
    fun write(title: String, now: Long = System.currentTimeMillis(), emit: (Appendable) -> Unit): File {
        val dir = File(root, UUID.randomUUID().toString())
        if (!dir.mkdirs()) throw IOException("Cannot create a GPX folder")
        try {
            val older = root.listFiles().orEmpty().filter { it != dir }.sortedByDescending { it.lastModified() }
            older.forEachIndexed { i, file ->
                val age = now - file.lastModified()
                if (age >= DAY || (age >= QUARTER_HOUR && i >= RETAIN - 1)) file.deleteRecursively()
            }
            val name = title.filter { it.isLetterOrDigit() || it in " ._-" }.take(60).trim(' ', '.').ifBlank { "Bushline" }
            val file = File(dir, "$name.gpx")
            file.bufferedWriter(bufferSize = 32 * 1024).use { emit(it) }
            return file
        } catch (failure: Exception) {
            dir.deleteRecursively()
            throw failure
        }
    }

    private companion object {
        const val QUARTER_HOUR = 900_000L
        const val DAY = 86_400_000L
        const val RETAIN = 8
    }
}
