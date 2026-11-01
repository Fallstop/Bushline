package nz.bushline.app.download

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

internal fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
internal fun sha256(file: File, check: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            check()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return hex(digest.digest())
}

/** Hook permits deterministic crash tests; production must keep the fsync implementation. */
open class DurableFiles {
    open fun syncDirectory(dir: File) {
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
    open fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(target.parentFile!!)
        if (source.parentFile != target.parentFile) syncDirectory(source.parentFile!!)
    }
    fun write(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + "~tmp")
        FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
        move(temp, target)
    }
    fun delete(file: File) {
        if (Files.deleteIfExists(file.toPath())) syncDirectory(file.parentFile!!)
    }
}

internal fun File.boundedBytes(limit: Int): ByteArray {
    require(length() <= limit)
    inputStream().use { input ->
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(result.size() + n <= limit)
            result.write(buffer, 0, n)
        }
        return result.toByteArray()
    }
}
