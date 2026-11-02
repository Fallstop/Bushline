package nz.bushline.app

import nz.bushline.app.imagery.PmTilesIndex
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections
import kotlin.concurrent.thread

/** One genuine AVIF cell of [layer], generated metadata and a loopback server independent of tileserver/. */
class TileApiFixture(val tile: nz.bushline.shared.tileapi.Tile, val avif: ByteArray, val layer: String = "aerial",
                     val attribution: String = "Bundled Tasman imagery; CC BY 4.0; test fixture") : AutoCloseable {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val origin = "http://127.0.0.1:${socket.localPort}"
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val objects = mutableMapOf<String, ByteArray>()
    init {
        val archive = archive(tile, avif)
        val hash = sha(archive)
        objects["/v1/o/$hash.pmtiles"] = archive
        val index = """{"schemaVersion":1,"layer":"$layer","release":"device-r1","cellZoom":${tile.z},"cells":[{"x":${tile.x},"y":${tile.y},"sha256":"$hash","bytes":${archive.size},"minzoom":${tile.z},"maxzoom":${tile.z},"sourceIds":[]}]}""".toByteArray()
        val indexUrl = "/v1/r/device-r1/layers/$layer/cells.json"
        objects[indexUrl] = index
        val tileJson = """{"tilejson":"3.0.0","name":"Test fixture","tiles":["/v1/r/device-r1/t/$layer/{z}/{x}/{y}"],"minzoom":${tile.z},"maxzoom":${tile.z},"bounds":[-180,-85,180,85],"attribution":"$attribution","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,"cellZoom":${tile.z},"cells":{"url":"$indexUrl","sha256":"${sha(index)}","bytes":${index.size},"count":1},"sources":[]}}""".toByteArray()
        val layerUrl = "/v1/r/device-r1/layers/$layer.json"
        objects[layerUrl] = tileJson
        objects["/v1/release"] = """{"schemaVersion":1,"release":"device-r1","published":"2026-11-01T00:00:00Z","retained":[],"layers":[{"id":"$layer","url":"$layerUrl","sha256":"${sha(tileJson)}","bytes":${tileJson.size}}]}""".toByteArray()
        objects["/v1/r/device-r1/t/$layer/${tile.z}/${tile.x}/${tile.y}"] = avif
        thread(isDaemon = true) {
            while (!socket.isClosed) try {
                socket.accept().use { connection ->
                    val input = connection.getInputStream().bufferedReader()
                    val request = input.readLine().split(' ')
                    val headers = mutableMapOf<String, String>()
                    while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break
                        headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim() }
                    val path = request[1]; requests += path
                    val data = objects[path]
                    val etag = data?.let { "\"sha256-${sha(it)}\"" }
                    val start = if (headers["if-range"] == etag) headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0 else 0
                    val code = if (data == null) 404 else if (start >= data.size) 416 else if (start > 0) 206 else 200
                    val body = if (data != null && code in setOf(200, 206)) data.copyOfRange(start, data.size) else byteArrayOf()
                    val response = buildString {
                        append("HTTP/1.1 $code Test\r\nConnection: close\r\nContent-Length: ${body.size}\r\n")
                        append("Cache-Control: ${if (path == "/v1/release") "no-cache" else "public, max-age=31536000, immutable, no-transform"}\r\n")
                        if (etag != null) append("ETag: $etag\r\nAccept-Ranges: bytes\r\n")
                        if (code == 206) append("Content-Range: bytes $start-${data!!.size - 1}/${data.size}\r\n")
                        if (code == 416) append("Content-Range: bytes */${data!!.size}\r\n")
                        append("Content-Type: ${if (path.endsWith("pmtiles")) "application/vnd.pmtiles" else if (path.contains("/t/")) "image/avif" else "application/json"}\r\n\r\n")
                    }
                    connection.getOutputStream().apply { write(response.toByteArray()); if (request[0] != "HEAD") write(body); flush() }
                }
            } catch (_: java.io.IOException) { }
        }
    }
    override fun close() = socket.close()
    companion object {
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun archive(t: nz.bushline.shared.tileapi.Tile, tile: ByteArray): ByteArray {
            val root = ByteArrayOutputStream()
            fun v(value: Long) { var n = value; while (n >= 128) { root.write(((n and 127) or 128).toInt()); n = n ushr 7 }; root.write(n.toInt()) }
            v(1); v(PmTilesIndex.tileId(t.z, t.x.toLong(), t.y.toLong())); v(1); v(tile.size.toLong()); v(1)
            val directory = root.toByteArray(); val dataOffset = 127L + directory.size
            val header = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
            header.put("PMTiles".toByteArray()); header.put(3)
            header.putLong(8, 127); header.putLong(16, directory.size.toLong())
            header.putLong(24, dataOffset); header.putLong(40, dataOffset); header.putLong(56, dataOffset)
            header.putLong(64, tile.size.toLong()); header.putLong(72, 1); header.putLong(80, 1); header.putLong(88, 1)
            header.put(96, 1); header.put(97, 1); header.put(98, 1); header.put(99, 5)
            header.put(100, t.z.toByte()); header.put(101, t.z.toByte())
            return header.array() + directory + tile
        }
    }
}
