package nz.bushline.app.download

import nz.bushline.shared.download.AreaRelease
import nz.bushline.shared.download.requireHash
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One compressed envelope per distinct release. All accesses are serialized by DownloadStore.
 * The envelope is durable before publishing any receipt that refers to it.
 */
internal class AreaSnapshots(
    private val dir: File,
    private val disk: DurableFiles,
    private val requireSpace: (Long) -> Unit,
) {
    private val loaded = mutableMapOf<String, AreaRelease>()

    fun keep(release: AreaRelease) {
        val hash = release.hash
        val bytes = release.bytes
        if (loaded[hash] === release) return
        require(sha256(bytes) == hash) { "Area release changed before installation" }
        if (loaded.containsKey(hash)) return
        val file = File(dir, "$hash.gz")
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer, 65536).use { it.write(bytes) }
        requireSpace(buffer.size().toLong() + 4096)
        disk.write(file, buffer.toByteArray())
        loaded[hash] = release
    }

    fun read(hash: String, count: Int): AreaRelease {
        requireHash(hash)
        require(count in 1..AreaRelease.MAX_BYTES)
        return loaded.getOrPut(hash) {
            val file = File(dir, "$hash.gz")
            require(file.length() in 1..(AreaRelease.MAX_BYTES + 65536).toLong())
            val data = ByteArray(count)
            file.inputStream().use { raw ->
                DataInputStream(GZIPInputStream(raw, 65536)).use { input ->
                    input.readFully(data)
                    require(input.read() == -1) { "Overlong area release" }
                }
            }
            require(sha256(data) == hash) { "Stored area release corrupted" }
            AreaRelease(hash, data)
        }.also { require(it.bytes.size == count) }
    }

    fun retain(hashes: Set<String>) {
        loaded.keys.retainAll(hashes)
        dir.listFiles().orEmpty().filter { it.extension == "gz" && it.nameWithoutExtension !in hashes }.forEach(disk::delete)
    }
}
