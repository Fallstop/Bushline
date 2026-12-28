package nz.bushline.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.sha256
import nz.bushline.app.topo.packBytes
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** The base file on the server and on the disk. The pointer beside it is the commit record, and names a file that was checked whole. */
internal class WatchFiles(
    private val root: File,
    private val origin: String?,
    private val http: () -> OkHttpClient,
    private val disk: DurableFiles = DurableFiles(),
    private val usableSpace: (File) -> Long = { it.usableSpace },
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

    /**
     * [check] throws to stop it. What is here by then stays and is gone on with: Android takes the network from an app
     * out of sight a few seconds after the watch app has closed.
     */
    fun download(at: Address, client: OkHttpClient = http(), check: () -> Unit = {}): GridPack {
        root.mkdirs()
        val target = File(root, at.name)
        val temp = File(root, at.name + PART)
        root.listFiles()?.forEach { if (it.name.endsWith(PART) && it != temp) it.delete() }
        if (temp.length() < at.bytes) try {
            if (usableSpace(root) - RESERVE < at.bytes - temp.length()) throw IOException("Insufficient storage")
            fetch(at, temp, client, check)
        } catch (e: IOException) {
            // Others need the room now. It is here again soon once there is some.
            if (usableSpace(root) < RESERVE) temp.delete()
            throw e
        }
        try {
            if (temp.length() != at.bytes || sha256(temp) != at.sha256) throw IOException("The watch's map has the wrong checksum")
            // One that this version cannot read must not take the place of one that it can.
            GridPack.open(temp, at.headBytes).use { if (it.what != "base") throw IOException("Not the base of the watch's map") }
            disk.move(temp, target)
            disk.write(pointer, at.json.toByteArray())
            return GridPack.open(target, at.headBytes)
        } finally {
            temp.delete()
        }
    }

    /** The rest of a file of which [temp] holds the beginning, or all of it from a server that gives no less. */
    private fun fetch(at: Address, temp: File, client: OkHttpClient, check: () -> Unit) {
        val origin = origin ?: throw IOException("No API origin")
        val from = temp.length()
        val request = Request.Builder().url(origin + at.url).header("Accept-Encoding", "identity")
            .apply { if (from > 0) header("Range", "bytes=$from-${at.bytes - 1}") }.build()
        client.newCall(request).execute().use { response ->
            val rest = response.code == 206 && response.header("Content-Range")?.startsWith("bytes $from-") == true
            val body = response.body?.takeIf { rest || response.code == 200 }
            if (body == null) {
                // A server that has no such rest would never have it.
                if (response.code == 206 || response.code == 416) temp.delete()
                throw IOException("HTTP ${response.code}")
            }
            FileOutputStream(temp, rest).use { out ->
                val buffer = ByteArray(64 shl 10)
                var read = if (rest) from else 0L
                body.byteStream().use { input ->
                    // One that is too long is told by its length, as one that is too short.
                    while (read <= at.bytes) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        read += count
                        out.write(buffer, 0, count)
                        check()
                    }
                }
                out.fd.sync()
            }
        }
    }

    /** Only [name] is kept. A part of the next one stays to be gone on with. */
    fun prune(name: String) {
        root.listFiles()?.forEach { if (it.name != name && it.extension == "tpk") it.delete() }
    }

    companion object {
        private const val POINTER = "watch.json"
        private const val PART = ".part"
        /** As much as area downloads leave free. */
        private const val RESERVE = 16L shl 20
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
