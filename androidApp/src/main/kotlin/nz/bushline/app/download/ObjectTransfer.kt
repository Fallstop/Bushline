package nz.bushline.app.download

import nz.bushline.shared.download.ObjectRef
import java.io.*
import java.util.concurrent.atomic.AtomicReference

enum class DownloadState { RUNNING, PAUSED, CANCELLED, FAILED, STORED }
class DownloadControl {
    private val requested = AtomicReference<DownloadState?>(null)
    fun pause() { requested.compareAndSet(null, DownloadState.PAUSED) }
    fun cancel() { requested.set(DownloadState.CANCELLED) }
    internal fun check() { requested.get()?.let { throw DownloadStopped(it) } }
}
class DownloadStopped(val state: DownloadState) : IOException("Download $state")
data class TransferProgress(val sha256: String, val durableBytes: Long, val totalBytes: Long)
internal data class PartialState(val ref: ObjectRef, val offset: Long, val state: DownloadState)

internal class ObjectTransfer(
    private val staging: File,
    private val objects: File,
    private val transport: DownloadTransport,
    private val disk: DurableFiles,
    private val requireSpace: (Long) -> Unit,
) {
    fun readState(hash: String): PartialState? {
        val file = File(staging, "$hash.state")
        if (!file.exists()) return null
        return DataInputStream(ByteArrayInputStream(file.boundedBytes(4096))).use {
            require(it.readInt() == 1)
            val ref = ObjectRef(it.readUTF(), it.readUTF(), it.readLong())
            require(it.readUTF() == ref.etag && ref.sha256 == hash)
            val offset = it.readLong()
            require(offset in 0..ref.bytes)
            val state = DownloadState.valueOf(it.readUTF())
            require(it.read() == -1)
            PartialState(ref, offset, state)
        }
    }

    private fun save(value: PartialState) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(1)
            it.writeUTF(value.ref.url)
            it.writeUTF(value.ref.sha256)
            it.writeLong(value.ref.bytes)
            it.writeUTF(value.ref.etag)
            it.writeLong(value.offset)
            it.writeUTF(value.state.name)
        }
        disk.write(File(staging, "${value.ref.sha256}.state"), bytes.toByteArray())
    }

    fun recover() {
        staging.listFiles().orEmpty().filter { it.name.endsWith(".state") }.forEach { file ->
            val state = readState(file.name.removeSuffix(".state"))!!
            val part = File(staging, "${state.ref.sha256}.part")
            val objectFile = File(objects, state.ref.sha256)
            if (objectFile.isFile && objectFile.length() == state.ref.bytes && sha256(objectFile) == state.ref.sha256) {
                disk.delete(part)
                disk.delete(file)
                return@forEach
            }
            val durable = if (part.length() < state.offset) 0L else state.offset
            if (part.exists()) RandomAccessFile(part, "rw").use { it.setLength(durable); it.fd.sync() }
            save(state.copy(offset = durable, state = if (state.state == DownloadState.RUNNING) DownloadState.PAUSED else state.state))
        }
        staging.listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach {
            if (!File(staging, it.name.removeSuffix(".part") + ".state").exists()) disk.delete(it)
        }
    }

    fun fetch(ref: ObjectRef, check: () -> Unit, progress: (TransferProgress) -> Unit): File {
        val target = File(objects, ref.sha256)
        if (target.exists()) {
            require(target.length() == ref.bytes && sha256(target, check) == ref.sha256) { "Stored object corrupted" }
            return target
        }
        val part = File(staging, "${ref.sha256}.part")
        val previous = readState(ref.sha256)
        // Same bytes can have multiple allowed suffixes; range identity is the hash, size and strong validator.
        require(previous == null || (previous.ref.sha256 == ref.sha256 && previous.ref.bytes == ref.bytes)) {
            "Partial identity changed"
        }
        var offset = previous?.offset ?: 0L
        if (part.length() < offset) offset = 0
        var saved = offset
        var lastProgress: Long? = null
        var state = PartialState(ref, offset, DownloadState.RUNNING)
        RandomAccessFile(part, "rw").use { output ->
            output.setLength(offset)
            output.fd.sync()
            save(state)
            fun checkpoint(status: DownloadState = DownloadState.RUNNING) {
                output.fd.sync()
                state = PartialState(ref, offset, status)
                save(state)
                saved = offset
            }
            try {
                var restarts = 0
                while (true) {
                    check()
                    requireSpace(ref.bytes - offset)
                    val headers = if (offset > 0) mapOf("Range" to "bytes=$offset-", "If-Range" to ref.etag) else emptyMap()
                    val restart = transport.get(ref.url, headers).use { response ->
                        check()
                        require(response.header("Content-Encoding") == null) { "Encoded object" }
                        if (response.status == 416) {
                            require(response.header("Content-Range") == "bytes */${ref.bytes}")
                            require(response.header("Content-Length") == "0")
                            if (offset == ref.bytes && output.length() == ref.bytes && sha256(part, check) == ref.sha256) {
                                return@use false
                            }
                            require(restarts++ == 0) { "Repeated 416" }
                            output.setLength(0)
                            offset = 0
                            checkpoint()
                            return@use true
                        }
                        require(response.status == 200 || response.status == 206) { "Object HTTP ${response.status}" }
                        require(response.header("ETag") == ref.etag) { "Object validator changed" }
                        val length = response.header("Content-Length")?.toLongOrNull()
                        when (response.status) {
                            200 -> {
                                require(length == ref.bytes && response.header("Content-Range") == null) { "Invalid full response" }
                                // Commit zero before writing a replacement full response.
                                output.setLength(0)
                                offset = 0
                                checkpoint()
                                requireSpace(ref.bytes)
                            }
                            206 -> {
                                require(response.header("Content-Range") == "bytes $offset-${ref.bytes - 1}/${ref.bytes}")
                                require(offset < ref.bytes && length == ref.bytes - offset) { "Invalid range length" }
                            }
                            else -> error("Object HTTP ${response.status}")
                        }
                        output.seek(offset)
                        val buffer = ByteArray(64 * 1024)
                        response.body.use { input ->
                            while (offset < ref.bytes) {
                                check()
                                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), ref.bytes - offset).toInt())
                                if (n < 0) throw EOFException("Premature object EOF")
                                if (n == 0) throw IOException("Zero-byte stream read")
                                check()
                                requireSpace(n.toLong())
                                output.write(buffer, 0, n)
                                offset += n
                                if (offset - saved >= 1024 * 1024) {
                                    checkpoint()
                                    val now = System.nanoTime()
                                    if (lastProgress == null || now - lastProgress!! >= 200_000_000L) {
                                        lastProgress = now
                                        progress(TransferProgress(ref.sha256, offset, ref.bytes))
                                    }
                                }
                            }
                            check()
                            require(input.read() == -1) { "Object exceeds declared length" }
                        }
                        false
                    }
                    if (!restart) break
                }
                checkpoint()
                if (output.length() != ref.bytes || sha256(part, check) != ref.sha256) {
                    output.setLength(0)
                    offset = 0
                    checkpoint(DownloadState.FAILED)
                    error("Object integrity mismatch")
                }
                check()
            } catch (failure: Exception) {
                val stopped = (failure as? DownloadStopped)?.state
                    ?: if (failure is java.util.concurrent.CancellationException) DownloadState.PAUSED else DownloadState.FAILED
                checkpoint(stopped)
                throw failure
            }
        }
        disk.move(part, target)
        disk.delete(File(staging, "${ref.sha256}.state"))
        progress(TransferProgress(ref.sha256, ref.bytes, ref.bytes))
        return target
    }
}
