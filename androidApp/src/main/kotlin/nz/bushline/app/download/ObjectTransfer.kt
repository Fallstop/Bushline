package nz.bushline.app.download

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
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
    private val pages: TilePages? = null,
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

    /**
     * Tile GETs do not support HTTP Range. Fetch their small, independently
     * verified bodies ahead of the writer. Keep callbacks, space checks, and
     * durable writes on the owner thread, in the same order as the area map.
     * One large tile may use its own full slot (at most 4 MiB).
     */
    fun fetchAll(refs: List<ObjectRef>, check: () -> Unit, progress: (TransferProgress) -> Unit) {
        if (refs.none { it.tileLayer != null }) {
            refs.forEach { fetch(it, check, progress) }
            return
        }
        runBlocking {
            val jobs = tileBatches(refs) { !File(objects, it.sha256).exists() && readState(it.sha256) == null }
            val pending = ArrayDeque<Pair<TileBatch, Deferred<List<ByteArray>>>>()
            var reserved = 0L
            suspend fun commit() {
                check()
                val (batch, task) = pending.removeFirst()
                val bytes = task.await()
                check()
                requireSpace(batch.bytes)
                if (pages != null && batch.refs.size > 1) pages.write(batch.refs, bytes)
                else for ((i, ref) in batch.refs.withIndex()) {
                    check()
                    disk.write(File(objects, ref.sha256), bytes[i])
                }
                for (ref in batch.refs) progress(TransferProgress(ref.sha256, ref.bytes, ref.bytes))
                reserved -= batch.bytes
            }
            for (batch in jobs) {
                check()
                val ref = batch.first
                // Resume old partials in their original journal. Keep complete
                // objects on the normal verification path.
                if (ref.tileLayer == null || File(objects, ref.sha256).exists() || readState(ref.sha256) != null) {
                    while (pending.isNotEmpty()) commit()
                    fetch(ref, check, progress)
                    continue
                }
                while (pending.isNotEmpty() && (pending.size >= 4 || reserved + batch.bytes > 1024 * 1024)) commit()
                reserved += batch.bytes
                pending.addLast(batch to async(Dispatchers.IO) {
                    if (ref.slice == null) listOf(tile(ref) { ensureActive() })
                    else range(batch) { ensureActive() }
                })
            }
            while (pending.isNotEmpty()) commit()
        }
    }

    private fun range(batch: TileBatch, check: () -> Unit): List<ByteArray> {
        val (archive, start) = requireNotNull(batch.first.slice)
        val last = start + batch.bytes - 1
        val tag = "\"sha256-${archive.sha256}\""
        val headers = mapOf("Range" to "bytes=$start-$last", "If-Match" to tag, "Accept-Encoding" to "identity")
        return transport.get(archive.url, headers).use { response ->
            require(response.status == 206) { "Object HTTP ${response.status}" }
            require(response.header("Content-Encoding") == null && response.header("ETag") == tag)
            require(response.header("Content-Range") == "bytes $start-$last/${archive.bytes}")
            require(response.header("Content-Length")?.toLongOrNull() == batch.bytes)
            response.body.use { input ->
                // Verify every published digest before making even the first
                // tile of this response visible to the durable writer.
                val parts = batch.refs.map { readTile(input, it, check) }
                require(input.read() == -1) { "Unexpected data after tile range" }
                parts
            }
        }
    }

    private fun readTile(input: InputStream, ref: ObjectRef, check: () -> Unit): ByteArray {
        val bytes = ByteArray(ref.bytes.toInt())
        var offset = 0
        while (offset < bytes.size) {
            check()
            val n = input.read(bytes, offset, minOf(64 * 1024, bytes.size - offset))
            if (n <= 0) throw EOFException("Incomplete tile")
            offset += n
        }
        require(sha256(bytes) == ref.sha256) { "Tile integrity mismatch" }
        return bytes
    }

    private fun tile(ref: ObjectRef, check: () -> Unit): ByteArray {
        val layer = requireNotNull(ref.tileLayer)
        val encoding = layer.compression.takeUnless { it == "none" }
        val headers = if (encoding == null) emptyMap() else mapOf("Accept-Encoding" to encoding)
        return transport.get(ref.url, headers).use { response ->
            require(response.status == 200) { "Tile HTTP ${response.status}" }
            require(response.header("Content-Encoding") == encoding && response.header("Content-Range") == null)
            require(response.header("Content-Length")?.toLongOrNull() == ref.bytes && response.header("ETag") == ref.etag)
            response.body.use { input ->
                val bytes = readTile(input, ref, check)
                require(input.read() == -1) { "Tile exceeds declared length" }
                bytes
            }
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
                    // The MVT tile's published hash is over the compressed bytes.
                    // Explicitly request that representation and keep it on disk.
                    val encoding = ref.tileLayer?.compression?.takeUnless { it == "none" }
                    val headers = buildMap {
                        if (offset > 0) {
                            put("Range", "bytes=$offset-")
                            put("If-Range", ref.etag)
                        }
                        if (encoding != null) put("Accept-Encoding", encoding)
                    }
                    val restart = transport.get(ref.url, headers).use { response ->
                        check()
                        require(response.header("Content-Encoding") == encoding) { "Wrong object encoding" }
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
