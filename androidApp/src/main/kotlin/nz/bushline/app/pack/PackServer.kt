package nz.bushline.app.pack

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.HttpResponse
import nz.bushline.app.download.OriginHttpTransport
import java.io.IOException
import java.net.URI

/** No pack server is configured for this build, so downloads are unavailable. */
class NoPackServer : IOException("No pack server configured")

/**
 * The store is created once with this transport; the origin behind it can be absent (no public
 * server yet) or swapped by instrumentation for a loopback test server. Production origins come
 * only from the build-time `bushline.packOrigin` property and must be plain trusted HTTPS.
 */
class PackServer(origin: String?) : DownloadTransport {
    @Volatile private var delegate: DownloadTransport? = origin?.takeIf { it.isNotBlank() }?.let {
        require(isAcceptableOrigin(it)) { "Pack origin must be https://host[:port] with no path, query or credentials" }
        OriginHttpTransport(it)
    }

    val configured: Boolean get() = delegate != null

    override fun get(path: String, headers: Map<String, String>): HttpResponse =
        (delegate ?: throw NoPackServer()).get(path, headers)

    /** Instrumentation only: routes the app's store to a controlled loopback server, or back to none. */
    internal fun replaceForTest(transport: DownloadTransport?) { delegate = transport }

    companion object {
        fun isAcceptableOrigin(origin: String): Boolean = runCatching {
            val u = URI(origin)
            u.scheme == "https" && !u.host.isNullOrBlank() && u.rawUserInfo == null &&
                u.rawPath.orEmpty() in setOf("", "/") && u.rawQuery == null && u.rawFragment == null
        }.getOrDefault(false)
    }
}
