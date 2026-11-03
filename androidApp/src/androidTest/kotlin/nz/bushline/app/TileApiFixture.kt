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

/**
 * Genuine AVIF [tiles] of [layer], packed into one archive per [cellZoom] cell, with generated metadata and
 * a loopback server independent of tileserver/.
 */
class TileApiFixture(val tiles: Map<nz.bushline.shared.tileapi.Tile, ByteArray>, val layer: String = "aerial",
                     val attribution: String = "Bundled Tasman imagery; CC BY 4.0; test fixture",
                     val cellZoom: Int = tiles.keys.minOf { it.z }) : AutoCloseable {
    /** One tile in a cell of its own zoom. */
    constructor(tile: nz.bushline.shared.tileapi.Tile, avif: ByteArray, layer: String = "aerial",
                attribution: String = "Bundled Tasman imagery; CC BY 4.0; test fixture") : this(mapOf(tile to avif), layer, attribution)

    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val origin = "http://127.0.0.1:${socket.localPort}"
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val objects = mutableMapOf<String, ByteArray>()
    init {
        val cells = tiles.entries.groupBy { (t, _) -> (t.x shr (t.z - cellZoom)) to (t.y shr (t.z - cellZoom)) }.map { (xy, members) ->
            val archive = archive(members.associate { it.key to it.value })
            val hash = sha(archive)
            objects["/v1/o/$hash.pmtiles"] = archive
            val zooms = members.map { it.key.z }
            """{"x":${xy.first},"y":${xy.second},"sha256":"$hash","bytes":${archive.size},"minzoom":${zooms.min()},"maxzoom":${zooms.max()},"sourceIds":[]}"""
        }
        // The layer starts no deeper than its cells, as published layers do; cells hold only the given zooms.
        val minZoom = minOf(cellZoom, tiles.keys.minOf { it.z }); val maxZoom = tiles.keys.maxOf { it.z }
        val index = """{"schemaVersion":1,"layer":"$layer","release":"device-r1","cellZoom":$cellZoom,"cells":[${cells.joinToString(",")}]}""".toByteArray()
        val indexUrl = "/v1/r/device-r1/layers/$layer/cells.json"
        objects[indexUrl] = index
        val tileJson = """{"tilejson":"3.0.0","name":"Test fixture","tiles":["/v1/r/device-r1/t/$layer/{z}/{x}/{y}"],"minzoom":$minZoom,"maxzoom":$maxZoom,"bounds":[-180,-85,180,85],"attribution":"$attribution","bushline":{"kind":"raster","format":"avif","tileCompression":"none","tileSize":512,"cellZoom":$cellZoom,"cells":{"url":"$indexUrl","sha256":"${sha(index)}","bytes":${index.size},"count":${cells.size}},"sources":[]}}""".toByteArray()
        val layerUrl = "/v1/r/device-r1/layers/$layer.json"
        objects[layerUrl] = tileJson
        objects["/v1/release"] = """{"schemaVersion":1,"release":"device-r1","published":"2026-11-01T00:00:00Z","retained":[],"layers":[{"id":"$layer","url":"$layerUrl","sha256":"${sha(tileJson)}","bytes":${tileJson.size}}]}""".toByteArray()
        tiles.forEach { (t, avif) -> objects["/v1/r/device-r1/t/$layer/${t.z}/${t.x}/${t.y}"] = avif }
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
        /** A PMTiles v3 archive: one root directory of single-tile runs, bodies stored contiguously in tile-id order. */
        private fun archive(tiles: Map<nz.bushline.shared.tileapi.Tile, ByteArray>): ByteArray {
            val sorted = tiles.entries.sortedBy { (t, _) -> PmTilesIndex.tileId(t.z, t.x.toLong(), t.y.toLong()) }
            val root = ByteArrayOutputStream()
            fun v(value: Long) { var n = value; while (n >= 128) { root.write(((n and 127) or 128).toInt()); n = n ushr 7 }; root.write(n.toInt()) }
            v(sorted.size.toLong())
            var last = 0L
            sorted.forEach { (t, _) -> val id = PmTilesIndex.tileId(t.z, t.x.toLong(), t.y.toLong()); v(id - last); last = id }
            sorted.forEach { v(1) }
            sorted.forEach { (_, b) -> v(b.size.toLong()) }
            // Offset + 1 for the first entry; 0 after it means "straight after the previous one".
            sorted.forEachIndexed { i, _ -> v(if (i == 0) 1 else 0) }
            val directory = root.toByteArray(); val dataOffset = 127L + directory.size
            val data = sorted.fold(ByteArray(0)) { acc, (_, b) -> acc + b }
            val zooms = sorted.map { it.key.z }
            val header = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
            header.put("PMTiles".toByteArray()); header.put(3)
            header.putLong(8, 127); header.putLong(16, directory.size.toLong())
            header.putLong(24, dataOffset); header.putLong(40, dataOffset); header.putLong(56, dataOffset)
            header.putLong(64, data.size.toLong()); header.putLong(72, sorted.size.toLong()); header.putLong(80, sorted.size.toLong()); header.putLong(88, sorted.size.toLong())
            header.put(96, 1); header.put(97, 1); header.put(98, 1); header.put(99, 5)
            header.put(100, zooms.min().toByte()); header.put(101, zooms.max().toByte())
            return header.array() + directory + data
        }
    }
}
