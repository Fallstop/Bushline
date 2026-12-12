package nz.bushline.app.tileapi

import nz.bushline.app.download.sha256
import nz.bushline.app.imagery.ImageryFixtures
import nz.bushline.shared.tileapi.*
import okhttp3.mockwebserver.*
import okio.Buffer
import java.io.Closeable
import java.util.zip.GZIPOutputStream

/** Generated, self-contained release; object responses implement strong If-Range resume. */
/** [changed] cells get different archive bytes, as a newer release would publish them. */
class FakeRelease(
    layers: List<Pair<String, String>> = listOf("aerial" to "avif", "topo50" to "png", "osm" to "mvt"),
    /** GeoJSON per file ID, published as the `doc` dataset when not empty. */
    doc: Map<String, String> = emptyMap(),
    val release: String = "r1", changed: Set<Pair<Int, Int>> = emptySet(),
) : Closeable {
    val server = MockWebServer()
    val paths = mutableMapOf<String, ByteArray>()
    val rawMvt = byteArrayOf(26, 0)
    val gzipMvt = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(rawMvt) } }.toByteArray()
    var corruptPath: String? = null
    /** Answer JSON metadata gzipped when the request allows it, as the server does; [gzipped] counts those answers. */
    var gzipJson = false
    val gzipped = java.util.concurrent.atomic.AtomicInteger()
    /** Cut the end off each gzipped answer: a whole response whose gzip is not. */
    var brokenGzip = false
    private val requested = java.util.concurrent.ConcurrentLinkedQueue<String>()
    fun requestedPaths(): List<String> = requested.toList()
    init {
        val entries = layers.map { (id, format) ->
            val data = when (format) {
                "mvt" -> gzipMvt
                "avif" -> java.util.Base64.getDecoder().decode("AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAADrbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAAB5pbG9jAAAAAEQAAAEAAQAAAAEAAAETAAAAKAAAAChpaW5mAAAAAAABAAAAGmluZmUCAAAAAAEAAGF2MDFDb2xvcgAAAABqaXBycAAAAEtpcGNvAAAAFGlzcGUAAAAAAAAAAQAAAAEAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBAAwAAAAAE2NvbHJuY2x4AAEADQAGgAAAABdpcG1hAAAAAAAAAAEAAQQBAoMEAAAAMG1kYXQSAAoIGAAGiAhoNCAyGhTHh4ZlAgggnlAAAABIWtlc1jBuBm5UyS8o")
                else -> java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGOQi9IAAAE6AKFJLpBmAAAAAElFTkSuQmCC")
            }
            fun archive(z: Int, x: Long, y: Long): Blob {
                val tile = if (z == 1 && (x.toInt() to y.toInt()) in changed) data + byteArrayOf(0) else data
                val bytes = ImageryFixtures.archive(listOf(Triple(z, x, y)), listOf(tile), false).also {
                    it[98] = if (format == "mvt") 2 else 1
                    it[99] = when (format) { "avif" -> 5; "png" -> 2; else -> 1 }
                }
                return Blob(sha256(bytes), bytes.size.toLong()).also { paths[it.url] = bytes }
            }
            fun obj(b: Blob) = "\"sha256\":\"${b.sha256}\",\"bytes\":${b.bytes}"
            val overview = archive(0, 0, 0)
            val cells = listOf(0 to 0, 0 to 1, 1 to 0).map { (x, y) ->
                val b = archive(1, x.toLong(), y.toLong())
                """{"x":$x,"y":$y,${obj(b)},"minzoom":1,"maxzoom":1,"sourceIds":[]}"""
            }
            val index = """{"schemaVersion":1,"layer":"$id","release":"$release","cellZoom":1,"cells":[${cells.joinToString(",")}]}""".toByteArray()
            val indexPath = "/v1/r/$release/layers/$id/cells.json"; paths[indexPath] = index
            val vector = if (format == "mvt") ""","vector_layers":[{"id":"earth","fields":{}}]""" else ""
            val schema = if (format == "mvt") ""","schema":{"name":"protomaps-basemap","version":"4.15.2"}""" else ""
            val layer = """{"tilejson":"3.0.0","name":"Test $id","tiles":["/v1/r/$release/t/$id/{z}/{x}/{y}"],"minzoom":0,"maxzoom":1,"bounds":[-180,-85,180,85],"attribution":"Test fixture"$vector,"bushline":{"kind":"${if (format == "mvt") "vector" else "raster"}","format":"$format","tileCompression":"${if (format == "mvt") "gzip" else "none"}","tileSize":1,"cellZoom":1,"overview":{${obj(overview)},"minzoom":0,"maxzoom":0},"cells":{"url":"$indexPath","sha256":"${sha256(index)}","bytes":${index.size},"count":3},"sources":[]$schema}}""".toByteArray()
            val path = "/v1/r/$release/layers/$id.json"; paths[path] = layer
            """{"id":"$id","url":"$path","sha256":"${sha256(layer)}","bytes":${layer.size}}"""
        }
        val datasets = if (doc.isEmpty()) "" else ""","datasets":[${FakeDatasets.publish(doc, paths)}]"""
        paths["/v1/release"] = """{"schemaVersion":1,"release":"$release","published":"2026-11-0${if (release == "r1") 1 else 2}T00:00:00Z","retained":[],"layers":[${entries.joinToString(",")}]$datasets}""".toByteArray()
        paths["/v1/r/r1/t/osm/1/0/0"] = gzipMvt
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                requested += path
                val bytes = paths[path] ?: return MockResponse().setResponseCode(404).setHeader("Cache-Control", "no-store")
                if (path.contains("/t/")) {
                    if (bytes.isEmpty()) return MockResponse().setResponseCode(204)
                    val mime = when {
                        "/t/osm/" in path -> "application/vnd.mapbox-vector-tile"
                        "/t/elevation/" in path -> "image/webp"
                        else -> "image/avif"
                    }
                    if (request.method == "HEAD") return MockResponse()
                        .apply { if ("/t/osm/" in path) setHeader("Content-Encoding", "gzip") }
                        .setHeader("Content-Type", mime).setHeader("Content-Length", bytes.size)
                        .setHeader("ETag", if (path == corruptPath) "unverified" else "\"sha256-${sha256(bytes)}\"")
                }
                val hash = sha256(bytes); val tag = "\"sha256-$hash\""
                val start = if (request.getHeader("If-Range") == tag) request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0 else 0
                if (start >= bytes.size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
                val sent = bytes.copyOfRange(start, bytes.size)
                if (path == corruptPath) sent[sent.lastIndex] = (sent.last() + 1).toByte()
                if (gzipJson && request.getHeader("Accept-Encoding") == "gzip" && (path == "/v1/release" || path.endsWith(".json"))) {
                    val whole = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(sent) } }.toByteArray()
                    val packed = if (brokenGzip) whole.copyOf(whole.size - 4) else whole
                    gzipped.incrementAndGet()
                    return MockResponse().setHeader("Content-Encoding", "gzip").setHeader("Vary", "Accept-Encoding").setBody(Buffer().write(packed))
                }
                return MockResponse().setResponseCode(if (start == 0) 200 else 206)
                    .setHeader("ETag", tag).setHeader("Cache-Control", "public, max-age=31536000, immutable, no-transform")
                    .apply { if (start > 0) setHeader("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                        if (path.contains("/t/osm/")) setHeader("Content-Encoding", "gzip") }
                    .setBody(Buffer().write(sent))
            }
        }
        server.start()
    }
    override fun close() = server.close()
}
