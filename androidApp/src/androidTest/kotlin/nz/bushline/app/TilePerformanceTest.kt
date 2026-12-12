package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.download.*
import nz.bushline.shared.download.AreaRelease
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * A fresh 72-object offline install. No external server or link required.
 * The artificial delay per GET separates storage time from request latency.
 */
@RunWith(AndroidJUnit4::class)
class TilePerformanceTest {
    @Test fun installTiles() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineTilePerformance") == "true")
        val parent = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val random = Random(812)
        val contents = linkedMapOf<String, ByteArray>()
        val layer = TileLayer.TERRAIN
        val parts = (0 until 72).associate { i ->
            val tile = Tile(13, 8000 + i % 9, 5100 + i / 9)
            val bytes = random.nextBytes(8192 + i % 9 * 10752)
            contents[layer.path("v1", tile)] = bytes
            tile to Blob(sha256(bytes), bytes.size.toLong())
        }
        val set = TileReceipt(layer, "v1", setOf("a".repeat(64)), parts)
        val snapshot = "{}".toByteArray()
        val manifest = HostedManifest.area("sample", "v1", set.blobs,
            release = AreaRelease(sha256(snapshot), snapshot), tiles = listOf(set))
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0L
        for (delay in listOf(0L, 25L)) {
            val source = contents.mapValues { (_, bytes) -> bytes to "\"sha256-${sha256(bytes)}\"" }
            val pending = AtomicInteger()
            val peak = AtomicInteger()
            val transport = DownloadTransport { path, _ ->
                val (bytes, tag) = source.getValue(path)
                val count = pending.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                if (delay > 0) Thread.sleep(delay)
                object : HttpResponse {
                    override val status = 200
                    override fun header(name: String): String? = when (name) {
                        "ETag" -> tag
                        "Content-Type" -> layer.mime
                        "Content-Length" -> bytes.size.toString()
                        else -> null
                    }
                    override val body = ByteArrayInputStream(bytes)
                    override fun close() { pending.decrementAndGet() }
                }
            }
            for (run in -1..5) {
                val dir = Files.createTempDirectory(parent.toPath(), "tiles-test").toFile()
                try {
                    DownloadStore(dir, transport).use { store ->
                        peak.set(0)
                        val before = allocated()
                        val start = System.nanoTime()
                        val pack = store.installBlocking(manifest)
                        val us = (System.nanoTime() - start) / 1000
                        val bytes = allocated() - before
                        check(pending.get() == 0)
                        check(pack.files.size == contents.size)
                        check(pack.files.all { (hash, file) -> sha256(file.readBytes()) == hash })
                        Log.i("BushlineTiles", "run=$run delay=$delay timeUs=$us allocated=$bytes peak=${peak.get()} stored=${manifest.totalUniqueBytes}")
                    }
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }
}
