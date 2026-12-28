package nz.bushline.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.hex
import nz.bushline.app.topo.packBytes
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The base file on the server and on the disk. The pointer beside it is the commit record, and names a file that was checked whole. */
internal class WatchFiles(
    private val root: File,
    private val origin: String?,
    private val http: () -> OkHttpClient,
    private val disk: DurableFiles = DurableFiles(),
) {
    /** What `/topo/watch.json` says of the base. */
    data class Address(val url: String, val bytes: Long, val sha256: String, val headBytes: Int) {
        val name get() = url.substringAfterLast('/')
        internal val json get() = """{"base":{"url":"$url","bytes":$bytes,"sha256":"$sha256","headBytes":$headBytes}}"""
    }

    private val pointer = File(root, POINTER)

    /**
     * The pack that is kept, or null. Only its length is checked: it had its name only once it was checked whole and
     * safe on the disk, and the watch waits while a phone that has just been woken gets here.
     */
    fun stored(): GridPack? {
        if (!pointer.isFile) return null
        val at = address(pointer.boundedBytes(MAX_POINTER).decodeToString()) ?: return null
        val file = File(root, at.name)
        return if (file.length() == at.bytes) GridPack.open(file, at.headBytes) else null
    }

    /** Where the newest is, or null while the server has none. */
    fun latest(): Address? {
        val origin = origin ?: throw IOException("No API origin")
        val request = Request.Builder().url("$origin/topo/$POINTER").build()
        return http().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            address(response.packBytes(null, false, MAX_POINTER).decodeToString())
        }
    }

    /** [check] throws to stop it. */
    fun download(at: Address, client: OkHttpClient = http(), check: () -> Unit = {}): GridPack {
        val origin = origin ?: throw IOException("No API origin")
        root.mkdirs()
        val target = File(root, at.name)
        val temp = File(root, at.name + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val request = Request.Builder().url(origin + at.url).header("Accept-Encoding", "identity").build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.takeIf { response.code == 200 } ?: throw IOException("HTTP ${response.code}")
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 shl 10)
                    var read = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            read += count
                            if (read > at.bytes) throw IOException("The watch's map is too large")
                            digest.update(buffer, 0, count)
                            out.write(buffer, 0, count)
                            check()
                        }
                    }
                    if (read != at.bytes || hex(digest.digest()) != at.sha256) throw IOException("The watch's map has the wrong checksum")
                    out.fd.sync()
                }
            }
            // One that this version cannot read must not take the place of one that it can.
            GridPack.open(temp, at.headBytes).use { if (it.what != "base") throw IOException("Not the base of the watch's map") }
            disk.move(temp, target)
            disk.write(pointer, at.json.toByteArray())
            return GridPack.open(target, at.headBytes)
        } finally {
            temp.delete()
        }
    }

    fun prune(name: String) {
        root.listFiles()?.forEach { if (it.name != name && it.extension in setOf("tpk", "part")) it.delete() }
    }

    companion object {
        private const val POINTER = "watch.json"
        private const val MAX_POINTER = 32 shl 10
        private const val MAX_HEAD = 1L shl 20
        private const val MAX_FILE = 256L shl 20
        private val URL = Regex("/topo/[A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.tpk")
        private val SHA256 = Regex("[0-9a-f]{64}")

        /** The base's entry in a pointer. A server that has none yet is no fault, and one that this cannot follow is. */
        internal fun address(pointer: String): Address? {
            val entry = Json.parseToJsonElement(pointer).jsonObject["base"] as? JsonObject ?: return null
            fun field(key: String) = entry[key] as? JsonPrimitive
            val at = Address(field("url")?.content.orEmpty(), field("bytes")?.longOrNull ?: 0, field("sha256")?.content.orEmpty(),
                field("headBytes")?.longOrNull?.takeIf { it in 1..MAX_HEAD }?.toInt() ?: 0)
            if (!URL.matches(at.url) || !SHA256.matches(at.sha256) || at.headBytes == 0 || at.bytes !in at.headBytes..MAX_FILE) {
                throw IOException("Unexpected address of the watch's map")
            }
            return at
        }
    }
}
