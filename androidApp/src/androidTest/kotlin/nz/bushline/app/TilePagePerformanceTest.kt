package nz.bushline.app

import android.os.Debug
import android.system.Os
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
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** A deterministic approximation of a 3 km Wellington selection. Equal
 * compressed byte counts and 96 exact ranges for both layouts. No radio.
 * Each trial installs, reopens and checks every tile in shuffled order.
 */
@RunWith(AndroidJUnit4::class)
class TilePagePerformanceTest {
    @Test fun compareCommits() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlinePagePerformance") == "true")
        val parent = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val data = Random(516).nextBytes(19_000_000)
        val archive = Blob(sha256(data),data.size.toLong())
        val parts = linkedMapOf<Tile,Blob>()
        val ranges = mutableMapOf<Tile,TileSlice>()
        var offset = 127
        repeat(960) { i ->
            val tile = Tile(18,258300+i%32,164040+i/32)
            val size = 9066 + 2048*(i%10)
            parts[tile] = Blob(sha256(data.copyOfRange(offset,offset+size)),size.toLong())
            ranges[tile] = TileSlice(archive,offset.toLong())
            offset += size
            if (i%10 == 9) offset += 7100
        }
        val set = TileReceipt(TileLayer.AERIAL,"nz",setOf(archive.sha256),parts,ranges)
        val snapshot = "{}".toByteArray()
        val manifest = HostedManifest.area("sample","nz",set.blobs,
            release = AreaRelease(sha256(snapshot),snapshot),tiles = listOf(set))
        val shuffled = set.blobs.shuffled(Random(173))
        val requests = AtomicInteger()
        val tag = "\"sha256-${archive.sha256}\""
        val bytes = archive.bytes
        val transport = DownloadTransport { path, headers ->
            check(path == archive.url && headers["If-Match"] == tag)
            val range = headers.getValue("Range").removePrefix("bytes=")
            val start = range.substringBefore('-').toInt()
            val length = range.substringAfter('-').toInt()+1-start
            requests.incrementAndGet()
            object : HttpResponse {
                override val status = 206
                override fun header(name: String) = when (name) {
                    "ETag" -> tag
                    "Content-Range" -> "bytes $range/$bytes"
                    "Content-Length" -> length.toString()
                    else -> null
                }
                override val body = ByteArrayInputStream(data,start,length)
                override fun close() {}
            }
        }
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0L
        fun elapsed(start: Long) = (System.nanoTime()-start)/1000
        for ((run, order) in listOf("AB","ABBA","BAAB","ABBA").withIndex()) for (variant in order) {
            val dir = Files.createTempDirectory(parent.toPath(), "tile-pages").toFile()
            try {
                val disk = DurableFiles(packBatches = variant == 'B')
                val store = DownloadStore(dir,transport,disk = disk)
                requests.set(0)
                val before = allocated()
                val start = System.nanoTime()
                store.use { check(it.installBlocking(manifest).dataStored) }
                val install = elapsed(start)
                val allocation = allocated() - before
                check(requests.get() == 96)
                val objects = File(dir,"objects").listFiles()!!
                val used = objects.sumOf { Os.stat(it.absolutePath).st_blocks*512L }
                val t = System.nanoTime()
                DownloadStore(dir,transport,disk = disk).use { reopened ->
                    reopened.acquire("sample")!!.use { lease ->
                        val pack = lease.pack
                        check(pack.dataStored)
                        val open = elapsed(t)
                        val readStart = System.nanoTime()
                        for ((digest,n) in shuffled) {
                            val raw = pack.tiles[digest]?.read() ?: pack.files.getValue(digest).readBytes()
                            check(raw.size.toLong() == n && sha256(raw) == digest)
                        }
                        val read = elapsed(readStart)
                        Log.i("BushlinePages","run=$run layout=$variant installUs=$install allocated=$allocation openUs=$open " +
                            "readUs=$read files=${objects.size} disk=$used raw=${manifest.totalUniqueBytes}")
                    }
                }
            } finally { dir.deleteRecursively() }
        }
    }
}
