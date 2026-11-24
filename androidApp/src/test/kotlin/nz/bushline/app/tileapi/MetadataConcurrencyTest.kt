package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.HttpResponse
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MetadataConcurrencyTest {
    @Test fun independentLayersLoadConcurrentlyAndStillVerifyBeforePublication() = FakeRelease().use { fake ->
        val entered = CountDownLatch(3)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val transport = DownloadTransport { path, _ ->
            if (path.contains("/layers/")) {
                val n = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, n) }
                entered.countDown()
                check(entered.await(5, TimeUnit.SECONDS)) { "Layer fetches serialized" }
                active.decrementAndGet()
            }
            val bytes = fake.paths.getValue(path)
            object : HttpResponse {
                override val status = 200
                override fun header(name: String): String? = null
                override val body = bytes.inputStream()
                override fun close() = body.close()
            }
        }
        val root = Files.createTempDirectory("metadata-concurrency").toFile()
        try {
            val client = MetadataClient(transport, root)
            val release = client.refresh()
            assertEquals(3, peak.get())
            assertEquals(release.release.id, client.lastVerified()!!.release.id)
            assertEquals(release.indices.map { it.layer.id }, client.lastVerified()!!.indices.map { it.layer.id })
            val layerPath = release.release.layers.first().json.url
            fake.paths[layerPath] = byteArrayOf(0)
            // A pointer that differs is fetched in full; the bad layer fails it and the stored release stays.
            fake.paths["/v1/release"] = fake.paths.getValue("/v1/release").decodeToString().replace("\"retained\":[]", "\"retained\": []").toByteArray()
            assertThrows(IllegalArgumentException::class.java) { client.refresh() }
            assertEquals(release.release.id, client.lastVerified()!!.release.id)
        } finally { root.deleteRecursively() }
    }
}
