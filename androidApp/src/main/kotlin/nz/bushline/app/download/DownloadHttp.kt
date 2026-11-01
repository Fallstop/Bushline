package nz.bushline.app.download

import nz.bushline.shared.download.*
import java.io.Closeable
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

interface HttpResponse : Closeable {
    val status: Int
    fun header(name: String): String?
    val body: InputStream
}
fun interface DownloadTransport {
    fun get(path: String, headers: Map<String, String>): HttpResponse
}

/** Redirects are deliberately disabled, including same-origin ones. */
class OriginHttpTransport(
    origin: String,
    allowLoopbackHttpForTests: Boolean = false,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 15_000,
) : DownloadTransport {
    private val origin = URI(origin)
    init {
        require(connectTimeoutMs in 1..60_000 && readTimeoutMs in 1..60_000)
        require(this.origin.host != null && this.origin.rawUserInfo == null)
        require(this.origin.rawPath in listOf("", "/") && this.origin.rawQuery == null && this.origin.rawFragment == null)
        require(this.origin.scheme == "https" || (allowLoopbackHttpForTests &&
            this.origin.scheme == "http" && this.origin.host in setOf("127.0.0.1", "[::1]", "::1")))
    }

    override fun get(path: String, headers: Map<String, String>): HttpResponse {
        require(path.startsWith("/") && !path.startsWith("//") && !path.contains('%') &&
            !path.contains('\\') && !path.contains('?') && !path.contains('#'))
        val uri = origin.resolve(path)
        require(uri.scheme == origin.scheme && uri.rawAuthority == origin.rawAuthority && uri.normalize() == uri)
        val connection = uri.toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.useCaches = false
        connection.setRequestProperty("Accept-Encoding", "identity")
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        return try {
            val code = connection.responseCode
            object : HttpResponse {
                override val status = code
                override fun header(name: String): String? = connection.getHeaderField(name)
                override val body: InputStream get() = connection.inputStream
                override fun close() { connection.disconnect() }
            }
        } catch (failure: Throwable) {
            connection.disconnect()
            throw failure
        }
    }
}

/** Synchronous IO API: invoke on an IO executor, never the main thread. */
class HostedMetadataClient(private val transport: DownloadTransport) {
    fun catalogue(): HostedCatalogue = HostedCatalogue.parse(fetch("/v1/catalogue"))
    fun manifest(catalogue: HostedCatalogue, ref: ManifestRef): HostedManifest {
        require(ref in catalogue.packs)
        val bytes = fetch(ref.url)
        require(bytes.size.toLong() == ref.bytes && sha256(bytes) == ref.sha256) { "Manifest integrity mismatch" }
        return HostedManifest.parse(bytes).also {
            require(it.packId == ref.packId && it.revision == ref.revision)
            catalogue.validate(it)
        }
    }

    private fun fetch(path: String): ByteArray = transport.get(path, emptyMap()).use { response ->
        require(response.status == 200) { "Metadata HTTP ${response.status}" }
        require(response.header("Content-Encoding") == null) { "Encoded metadata" }
        val length = response.header("Content-Length")?.toLongOrNull()
        require(length != null && length in 1..METADATA_LIMIT.toLong())
        val bytes = response.body.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= length) { "Metadata exceeds declared length" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        require(bytes.size.toLong() == length) { "Truncated metadata" }
        bytes
    }
}
