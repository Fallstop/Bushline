package nz.bushline.app.pack

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.HttpResponse
import nz.bushline.shared.download.HostedManifest
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** A small pack with the five components the Alidade binding needs; bytes are synthetic, not map data. */
class TestPack(val id: String = "test-pack", val revision: String = "r1", vectorBytes: Int = 3 * 1024 * 1024 + 17) {
    val objects: Map<String, Pair<String, ByteArray>> = mapOf(
        "vector" to ("pmtiles" to ByteArray(vectorBytes) { (it % 249 + revision.hashCode()).toByte() }),
        "topo" to ("pmtiles" to ByteArray(4096) { (it % 241).toByte() }),
        "doc-tracks" to ("geojson" to """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:T1","geometry":{"type":"LineString","coordinates":[[173.0,-41.0],[173.01,-41.0]]},"properties":{"assetId":"T1","name":"Test Track"}}]}""".toByteArray()),
        "doc-huts" to ("geojson" to """{"type":"FeatureCollection","features":[]}""".toByteArray()),
        "attribution" to ("text" to "Credits $revision".toByteArray()),
    )

    private fun ext(format: String) = if (format == "text") "txt" else format
    private fun component(id: String, path: Boolean): String {
        val (format, data) = objects.getValue(id)
        val h = sha(data)
        val loc = if (path) """"localPath":"data/$h.${ext(format)}"""" else """"url":"/objects/$h.${ext(format)}""""
        val cov = if (id == "topo") ""","coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[173.0,-41.02],[173.1,-41.02],[173.1,-40.92],[173.0,-40.92],[173.0,-41.02]]]}}""" else ""
        return """{"id":"$id","format":"$format","sha256":"$h","bytes":${data.size}$cov,$loc}"""
    }

    val manifestJson: String = """{"schemaVersion":1,"packId":"$id","revision":"$revision","fixtureManifestSha256":"${"a".repeat(64)}",
        "fixture":{"manifestVersion":1,"packId":"$id","revision":"$revision","coverageLabel":"Test area; partial","bbox":[173.0,-41.02,173.1,-40.92],
         "integrationReady":false,"dependencies":{"status":"missing"},"sources":[],
         "components":[${objects.keys.joinToString(",") { component(it, true) }}]},
        "components":[${objects.keys.joinToString(",") { component(it, false) }}],
        "delivery":{"mode":"same-origin-objects","hosted":true}}"""
    val manifest: HostedManifest = HostedManifest.parse(manifestJson.toByteArray())
    val manifestUrl = "/v1/packs/$id/$revision/manifest.json"

    fun files(): Map<String, ByteArray> = objects.values.associate { (f, d) -> "/objects/${sha(d)}.${ext(f)}" to d } +
        (manifestUrl to manifestJson.toByteArray())

    fun catalogueEntry() = """{"packId":"$id","revision":"$revision","url":"$manifestUrl","sha256":"${sha(manifestJson.toByteArray())}","bytes":${manifestJson.toByteArray().size}}"""
    fun objectEntries() = objects.values.map { (f, d) -> """{"url":"/objects/${sha(d)}.${ext(f)}","sha256":"${sha(d)}","bytes":${d.size}}""" }
}

/** Follows the backend contract: 200 full, 206 for Range with matching If-Range, strong SHA ETags. */
class FakePackServer(vararg packs: TestPack) : DownloadTransport {
    @Volatile var packs = packs.toList()
    @Volatile var failObjects = false
    @Volatile var corrupt: String? = null
    /** Called after each 64 KiB chunk of an object body; tests use it to pause or cancel mid-transfer. */
    @Volatile var onChunk: (Long) -> Unit = {}
    val requests = java.util.Collections.synchronizedList(mutableListOf<String>())

    override fun get(path: String, headers: Map<String, String>): HttpResponse {
        requests += path
        if (path == "/v1/catalogue") {
            val body = """{"schemaVersion":1,"packs":[${packs.joinToString(",") { it.catalogueEntry() }}],
                "objects":[${packs.flatMap { it.objectEntries() }.distinct().joinToString(",")}]}""".toByteArray()
            return Resp(200, mapOf("Content-Length" to "${body.size}"), ByteArrayInputStream(body))
        }
        val data = packs.firstNotNullOfOrNull { it.files()[path] } ?: return Resp(404, mapOf("Content-Length" to "0"))
        if (path.startsWith("/v1/")) return Resp(200, mapOf("Content-Length" to "${data.size}"), ByteArrayInputStream(data))
        if (failObjects) throw IOException("connection reset")
        val tag = "\"sha256-${sha(data)}\""
        val start = headers["Range"]?.takeIf { headers["If-Range"] == tag }?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val bytes = if (corrupt == path) data.copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() } else data
        val h = mutableMapOf("ETag" to tag, "Content-Length" to "${data.size - start}")
        if (start > 0) h["Content-Range"] = "bytes $start-${data.size - 1}/${data.size}"
        return Resp(if (start > 0) 206 else 200, h, Chunked(bytes, start))
    }

    private inner class Chunked(private val data: ByteArray, private var pos: Int) : InputStream() {
        override fun read(): Int = if (pos >= data.size) -1 else data[pos++].toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, data.size - pos, 64 * 1024)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            onChunk(pos.toLong())
            return n
        }
    }

    private class Resp(override val status: Int, private val h: Map<String, String>, override val body: InputStream = ByteArrayInputStream(byteArrayOf())) : HttpResponse {
        override fun header(name: String) = h.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun close() = body.close()
    }
}
