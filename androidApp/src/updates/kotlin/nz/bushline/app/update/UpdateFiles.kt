package nz.bushline.app.update

import nz.bushline.app.download.sha256
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** The one APK that is kept until it is installed, and the part of it that has come so far. */
internal class UpdateFiles(private val dir: File, private val http: () -> OkHttpClient, private val room: (File) -> Long = File::getUsableSpace) {
    class NoSpace : IOException("Not enough space")
    class Damaged : IOException("Not the file that was published")

    private fun whole(r: AppRelease) = File(dir, "${r.code}.apk")
    private fun part(r: AppRelease) = File(dir, "${r.code}.part")

    /** Reads the whole file again: what is installed is what was published. */
    fun kept(r: AppRelease): File? = whole(r).takeIf { it.length() == r.bytes && sha256(it) == r.sha256 }

    /** Goes on where an earlier download stopped. [progress] may throw to stop this one. */
    fun download(r: AppRelease, progress: (Long) -> Unit): File {
        kept(r)?.let { return it }
        dir.mkdirs()
        prune(r)
        val part = part(r)
        if (part.length() > r.bytes) part.delete()
        // Android copies the file once more to install it.
        if (room(dir) < 2 * r.bytes - part.length()) throw NoSpace()
        if (part.length() < r.bytes) fetch(r, part, progress)
        if (part.length() != r.bytes) throw IOException("Download ended early")
        if (sha256(part) != r.sha256) { part.delete(); throw Damaged() }
        if (!part.renameTo(whole(r))) throw IOException("Cannot keep the update")
        return whole(r)
    }

    private fun fetch(r: AppRelease, part: File, progress: (Long) -> Unit) {
        val from = part.length()
        val request = Request.Builder().url(r.url).header("Accept-Encoding", "identity")
            .apply { if (from > 0) header("Range", "bytes=$from-") }.build()
        http().newCall(request).execute().use { response ->
            val goesOn = response.code == 206 && response.header("Content-Range")?.startsWith("bytes $from-") == true
            if (!goesOn && response.code != 200) throw IOException("HTTP ${response.code}")
            FileOutputStream(part, goesOn).use { out ->
                val buffer = ByteArray(64 shl 10)
                var done = if (goesOn) from else 0L
                val input = response.body!!.byteStream()
                while (true) {
                    progress(done)
                    val n = input.read(buffer)
                    if (n < 0) break
                    done += n
                    if (done > r.bytes) { part.delete(); throw Damaged() }
                    out.write(buffer, 0, n)
                }
                out.fd.sync()
            }
        }
    }

    /** Leaves only the files of [r]. */
    fun prune(r: AppRelease?) {
        val keep = r?.let { setOf(whole(it).name, part(it).name) }.orEmpty()
        dir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }
}
