package nz.bushline.app.download

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

internal fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
internal fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
    val digits = "0123456789abcdef"
    for (byte in bytes) {
        val value = byte.toInt() and 255
        append(digits[value ushr 4])
        append(digits[value and 15])
    }
}
internal fun sha256(file: File, check: () -> Unit = {}, progress: ((Long) -> Unit)? = null): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            check()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            progress?.invoke(n.toLong())
        }
    }
    return hex(digest.digest())
}

/** Hook permits deterministic crash tests; production must keep the fsync implementation. */
open class DurableFiles(internal val packBatches: Boolean = true) {
    open fun syncDirectory(dir: File) {
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
    open fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(target.parentFile!!)
        if (source.parentFile != target.parentFile) syncDirectory(source.parentFile!!)
    }
    fun write(target: File, bytes: ByteArray, parts: List<ByteArray> = emptyList()) {
        val temp = File(target.parentFile, target.name + "~tmp")
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            for (part in parts) out.write(part)
            out.fd.sync()
        }
        move(temp, target)
    }
    fun delete(file: File) {
        if (Files.deleteIfExists(file.toPath())) syncDirectory(file.parentFile!!)
    }
}

internal fun File.boundedBytes(limit: Int): ByteArray {
    // Size and bytes come from one open file even if a newer revision is renamed over its path.
    return inputStream().use { input ->
        val length = input.channel.size()
        require(length in 0..limit.toLong())
        val bytes = ByteArray(length.toInt())
        java.io.DataInputStream(input).readFully(bytes)
        require(input.read() == -1)
        bytes
    }
}
