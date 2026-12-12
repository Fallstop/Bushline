package nz.bushline.app.topo

import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.hex
import nz.bushline.app.download.sha256
import nz.bushline.app.topo.WalkNetwork.Companion.headLength
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class WalkPack(val at: WalkNetwork.Address, val head: ByteArray, val pointer: ByteArray, val whole: File? = null) {
    val name get() = at.name
    val downloadable get() = at.sha256 != null && at.bytes >= head.size
}

/**
 * A small pointer is the commit record. A new header alone must never displace an entire
 * country already on disk. Only a fully verified pack can replace one kept offline.
 */
internal class WalkFiles(
    private val root: File,
    private val origin: String?,
    private val http: () -> OkHttpClient,
    private val disk: DurableFiles = DurableFiles(),
) {
    private val pointer = File(root, POINTER)

    fun stored(): WalkPack? {
        if (!pointer.isFile) return null
        val bytes = pointer.boundedBytes(MAX_POINTER)
        val at = WalkNetwork.address(bytes.decodeToString()) ?: return null
        val whole = File(root, at.name)
        if (whole.isFile && whole.length() == at.bytes && at.sha256 != null && sha256(whole) == at.sha256) {
            val head = whole.inputStream().use { stream ->
                val input = DataInputStream(stream)
                val prefix = ByteArray(12).also(input::readFully)
                val length = headLength(prefix)
                prefix.copyOf(length).also { input.readFully(it, prefix.size, length - prefix.size) }
            }
            return WalkPack(at, head, bytes, whole)
        }
        val header = File(root, "${at.name}.head")
        if (!header.isFile) return null
        val head = header.boundedBytes(MAX_HEAD)
        if (headLength(head) != head.size) throw IOException("Short walking network header")
        return WalkPack(at, head, bytes)
    }

    fun latest(current: WalkPack?): WalkPack {
        val pointer = get("/topo/$POINTER")
        val at = WalkNetwork.address(pointer.decodeToString()) ?: throw IOException("Unexpected network address")
        if (at.bytes > MAX_FILE) throw IOException("Unexpected network size")
        if (at == current?.at) return current
        if (at.name == current?.name && current.whole != null) throw IOException("Network changed at an immutable address")
        val first = minOf(HEAD_GUESS, at.bytes.takeIf { it > 0 } ?: HEAD_GUESS)
        var head = get(at.url, 0L until first)
        val length = headLength(head)
        if (at.bytes in 1 until length.toLong()) throw IOException("Network shorter than its header")
        head = if (length <= head.size) head.copyOf(length) else get(at.url, 0L until length)
        if (head.size != length) throw IOException("Short network header")
        return WalkPack(at, head, pointer)
    }

    fun download(n: WalkPack, client: OkHttpClient = http(), progress: (Long) -> Unit): WalkPack {
        val at = n.at
        if (origin == null || !n.downloadable || at.bytes > MAX_FILE) throw IOException("Cannot verify this network")
        root.mkdirs()
        val target = File(root, at.name)
        val temp = File(root, at.name + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val request = Request.Builder().url(origin + at.url).header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.takeIf { response.code == 200 } ?: throw IOException("HTTP ${response.code}")
                if (body.contentLength() != -1L && body.contentLength() != at.bytes) throw IOException("Unexpected network length")
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 shl 10)
                    var read = 0L
                    var next = 256 * 1024L
                    body.byteStream().use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            read += count
                            if (read > at.bytes) throw IOException("Network too large")
                            digest.update(buffer, 0, count)
                            out.write(buffer, 0, count)
                            if (read >= next) { progress(read); next = read + 256 * 1024 }
                        }
                    }
                    if (read != at.bytes || hex(digest.digest()) != at.sha256) throw IOException("Network checksum mismatch")
                    out.fd.sync()
                }
            }
            val header = temp.inputStream().use { ByteArray(n.head.size).also(DataInputStream(it)::readFully) }
            if (!header.contentEquals(n.head)) throw IOException("Network header changed")
            if (target.isDirectory) target.deleteRecursively()
            disk.move(temp, target)
            return WalkPack(at, n.head, n.pointer, target)
        } finally {
            temp.delete()
        }
    }

    fun commit(n: WalkPack) {
        root.mkdirs()
        if (n.whole == null) disk.write(File(root, "${n.name}.head"), n.head)
        disk.write(pointer, n.pointer)
    }

    /** Called after publication and after any query on the previous revision has finished. */
    fun prune(n: WalkPack) {
        val keep = if (n.whole != null) setOf(POINTER, n.name) else setOf(POINTER, "${n.name}.head", "${n.name}$TILES")
        root.listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    fun blockFile(n: WalkPack, index: Int) = File(File(root, n.name + TILES), index.toString())

    fun readBlock(n: WalkPack, t: NetWire.Block, connected: Boolean = true): ByteArray {
        val file = blockFile(n, t.tile)
        if (file.length() == t.length.toLong()) runCatching { return file.boundedBytes(t.length) }
        if (!connected) throw IOException("Walking network tile unavailable offline")
        val bytes = get(n.at.url, t.offset until t.offset + t.length, partial = true)
        if (bytes.size != t.length) throw IOException("Short network tile")
        // These tiles can be fetched again. Do not fsync the phone on every routing request.
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) temp.delete()
        }
        return bytes
    }

    /** Bound even chunked responses. A server ignoring Range can supply a header, never a tile. */
    private fun get(path: String, range: LongRange? = null, partial: Boolean = false): ByteArray {
        val origin = origin ?: throw IOException("No API origin")
        val request = Request.Builder().url(origin + path).apply {
            range?.let { header("Range", "bytes=${it.first}-${it.last}"); header("Accept-Encoding", "identity") }
        }.build()
        http().newCall(request).execute().use { response ->
            if (!response.isSuccessful || (partial && response.code != 206)) throw IOException("HTTP ${response.code}")
            return response.packBytes(range, partial, MAX_POINTER)
        }
    }

    private companion object {
        const val POINTER = "network.json"
        const val TILES = ".tiles"
        const val MAX_POINTER = 32 shl 10
        const val HEAD_GUESS = 64L shl 10
        const val MAX_HEAD = 4 shl 20
        const val MAX_FILE = 256L shl 20
    }
}
