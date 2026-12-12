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
    private val open: (java.net.URL) -> java.net.URLConnection = { it.openConnection() },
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
        val connection = open(uri.toURL()) as HttpURLConnection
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
