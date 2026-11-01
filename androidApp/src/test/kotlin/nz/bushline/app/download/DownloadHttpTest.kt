package nz.bushline.app.download

import com.sun.net.httpserver.HttpServer
import nz.bushline.shared.download.HostedCatalogue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress

class DownloadHttpTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun realLoopbackHttpFreshTransferAndResumeAfterRecreation() {
        val bytes = ByteArray(2 * 1024 * 1024 + 9) { (it % 251).toByte() }
        val manifest = hosted(bytes)
        val ref = manifest.components.single().objectRef
        val ranges = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(ref.url) { exchange ->
            try {
                assertEquals("identity", exchange.requestHeaders.getFirst("Accept-Encoding"))
                val range = exchange.requestHeaders.getFirst("Range")
                ranges += range
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                exchange.responseHeaders.add("ETag", ref.etag)
                if (range != null) {
                    assertEquals(ref.etag, exchange.requestHeaders.getFirst("If-Range"))
                    exchange.responseHeaders.add("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
                }
                exchange.sendResponseHeaders(if (range == null) 200 else 206, (bytes.size - start).toLong())
                exchange.responseBody.use { it.write(bytes, start, bytes.size - start) }
            } finally { exchange.close() }
        }
        server.start()
        try {
            val transport = OriginHttpTransport("http://127.0.0.1:${server.address.port}", true)
            val control = DownloadControl()
            var pausedBytes = 0L
            DownloadStore(temp.root, transport, safetyReserveBytes = 0).use { store ->
                assertThrows(DownloadStopped::class.java) {
                    store.installBlocking(manifest, control::check) {
                        pausedBytes = it.durableBytes
                        control.pause()
                    }
                }
            }
            // Socket reads may cross the checkpoint threshold without ending exactly on it.
            assertTrue(pausedBytes in 1048576L until (1048576L + 65536L))
            DownloadStore(temp.root, transport, safetyReserveBytes = 0).use { store ->
                store.installBlocking(manifest)
                store.acquire("test-pack")!!.use { assertArrayEquals(bytes, it.pack.files.getValue("vector").readBytes()) }
            }
            assertEquals(listOf(null, "bytes=$pausedBytes-"), ranges)
        } finally { server.stop(0) }
    }

    @Test fun rejectsUntrustedOriginsAndRedirects() {
        assertThrows(IllegalArgumentException::class.java) { OriginHttpTransport("http://example.com", true) }
        assertThrows(IllegalArgumentException::class.java) { OriginHttpTransport("http://127.0.0.1") }
        assertThrows(IllegalArgumentException::class.java) { OriginHttpTransport("https://user:pass@example.com") }
        assertThrows(IllegalArgumentException::class.java) { OriginHttpTransport("https://example.com/path") }
        val transport = OriginHttpTransport("https://example.com")
        for (path in listOf("//evil/x", "/%2e%2e/x", "/a/../b", "/x?q=1")) {
            assertThrows(IllegalArgumentException::class.java) { transport.get(path, emptyMap()) }
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/catalogue") {
            it.responseHeaders.add("Location", "https://untrusted.invalid/catalogue")
            it.sendResponseHeaders(302, -1)
            it.close()
        }
        server.start()
        try {
            val client = HostedMetadataClient(OriginHttpTransport("http://127.0.0.1:${server.address.port}", true))
            assertThrows(IllegalArgumentException::class.java) { client.catalogue() }
        } finally { server.stop(0) }
    }

    @Test fun metadataBoundAndManifestHashAreEnforced() {
        val manifest = hosted(byteArrayOf(1))
        val bytes = manifest.originalJson.toByteArray()
        val hash = sha256(bytes)
        val catalogue = HostedCatalogue.parse("""{"schemaVersion":1,"packs":[
            {"packId":"test-pack","revision":"r1","url":"/v1/packs/test-pack/r1/manifest.json",
             "sha256":"$hash","bytes":${bytes.size}}],"objects":[
            {"url":"${manifest.components.single().objectRef.url}","sha256":"${manifest.components.single().objectRef.sha256}","bytes":1}]}""".toByteArray())
        val good = HostedMetadataClient { _, _ -> Response(200, mapOf("Content-Length" to bytes.size.toString()), bytes.inputStream()) }
        assertEquals(manifest.originalJson, good.manifest(catalogue, catalogue.packs.single()).originalJson)
        val bad = bytes.copyOf().also { it[0] = 32 }
        assertThrows(IllegalArgumentException::class.java) {
            HostedMetadataClient { _, _ -> Response(200, mapOf("Content-Length" to bad.size.toString()), bad.inputStream()) }
                .manifest(catalogue, catalogue.packs.single())
        }
        assertThrows(IllegalArgumentException::class.java) {
            HostedMetadataClient { _, _ -> Response(200, mapOf("Content-Length" to "262145")) }.catalogue()
        }
    }
}
