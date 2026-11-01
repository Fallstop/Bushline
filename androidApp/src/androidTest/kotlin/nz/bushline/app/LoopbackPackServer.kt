package nz.bushline.app

import android.content.res.AssetManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A controlled loopback stand-in for the hosted backend, test-only. It serves the APK's staged
 * Anchorage fixture objects (the real verified bytes) under the backend's documented contract:
 * catalogue, hash-addressed hosted manifest, strong `sha256-` ETags, single Range/If-Range 206s.
 * It is evidence that the client works end to end, not that a production server exists.
 */
class LoopbackPackServer(assets: AssetManager, private val chunkDelayMillis: Long = 0) : AutoCloseable {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val origin = "http://127.0.0.1:${socket.localPort}"
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val routes = mutableMapOf<String, ByteArray>()
    val manifest: nz.bushline.shared.download.HostedManifest
    val totalObjectBytes: Long

    init {
        val manifestBytes = assets.open("packs/anchorage/manifest.json").readBytes()
        val fixture = Json.parseToJsonElement(manifestBytes.decodeToString()).jsonObject
        val components = fixture.getValue("components").jsonArray.map { it.jsonObject }
        val hostedComponents = components.map { c ->
            val format = c.getValue("format").jsonPrimitive.content
            val sha = c.getValue("sha256").jsonPrimitive.content
            val url = "/objects/$sha.${if (format == "text") "txt" else format}"
            routes[url] = assets.open("packs/anchorage/objects/" + c.getValue("localPath").jsonPrimitive.content.substringAfterLast('/')).readBytes()
            JsonObject(c - "localPath" + ("url" to JsonPrimitive(url)))
        }
        totalObjectBytes = routes.values.sumOf { it.size.toLong() }
        val packId = fixture.getValue("packId").jsonPrimitive.content
        val revision = fixture.getValue("revision").jsonPrimitive.content
        val hosted = JsonObject(mapOf(
            "schemaVersion" to JsonPrimitive(1), "packId" to JsonPrimitive(packId), "revision" to JsonPrimitive(revision),
            "fixtureManifestSha256" to JsonPrimitive(sha(manifestBytes)), "fixture" to fixture,
            "components" to JsonArray(hostedComponents),
            "delivery" to JsonObject(mapOf("mode" to JsonPrimitive("same-origin-objects"), "hosted" to JsonPrimitive(true))),
        )).toString().toByteArray()
        manifest = nz.bushline.shared.download.HostedManifest.parse(hosted)
        val manifestUrl = "/v1/packs/$packId/$revision/manifest.json"
        routes[manifestUrl] = hosted
        routes["/v1/catalogue"] = """{"schemaVersion":1,"packs":[{"packId":"$packId","revision":"$revision","url":"$manifestUrl",
            "sha256":"${sha(hosted)}","bytes":${hosted.size}}],"objects":[${routes.filterKeys { it.startsWith("/objects/") }.entries
            .joinToString(",") { (u, b) -> """{"url":"$u","sha256":"${sha(b)}","bytes":${b.size}}""" }}]}""".toByteArray()
        thread(isDaemon = true, name = "loopback-pack-server") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(client) }; runCatching { client.close() } }
            }
        }
    }

    private fun serve(client: Socket) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
        val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val range = headers["range"]
        requests += if (range != null) "$path $range" else path
        val out = client.getOutputStream()
        val body = routes[path] ?: return out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        val tag = "\"sha256-${sha(body)}\""
        val start = if (path.startsWith("/objects/") && range != null && headers["if-range"] == tag)
            range.removePrefix("bytes=").removeSuffix("-").toIntOrNull()?.takeIf { it in 0 until body.size } else null
        val head = StringBuilder(if (start != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        head.append("Content-Length: ${body.size - (start ?: 0)}\r\nETag: $tag\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
        if (start != null) head.append("Content-Range: bytes $start-${body.size - 1}/${body.size}\r\n")
        out.write(head.append("\r\n").toString().toByteArray())
        var pos = start ?: 0
        while (pos < body.size) {
            val n = minOf(64 * 1024, body.size - pos)
            out.write(body, pos, n)
            out.flush()
            pos += n
            if (chunkDelayMillis > 0 && path.startsWith("/objects/")) Thread.sleep(chunkDelayMillis)
        }
    }

    override fun close() = socket.close()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
