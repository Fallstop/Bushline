package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.tileapi.MetadataClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.system.measureNanoTime

/**
 * Opt-in with bushlineMetadataPerformance=true after loading a real release in the test build.
 * Use new clients each time. No catalogue writes or requests during the measured work.
 */
@RunWith(AndroidJUnit4::class)
class MetadataPerformanceTest {
    @Test fun loadNationalCatalogue() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineMetadataPerformance") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "tile-api/metadata")
        val offline = DownloadTransport { _, _ -> error("reading a stored catalogue must not need the network") }
        fun client() = MetadataClient(offline, directory)
        val stored = checkNotNull(client().lastVerified()) { "Open the app once to fetch the national release" }
        val size = stored.indices.sumOf { it.cells.size }
        check(size > 1_000) { "Use a national release for this test" }
        val bytes = directory.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
        val contents = stored.snapshot
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
        repeat(2) { check(client().lastVerified()!!.release == stored.release) }
        repeat(9) { round ->
            val reader = client()
            val before = allocated()
            val t = System.nanoTime()
            val read = reader.lastVerified()!!
            val ns = System.nanoTime()-t
            val allocated = allocated()-before
            val same = measureNanoTime { check(reader.decode(contents) === read) }
            check(read.indices == stored.indices && read.datasets.map { it.dataset } == stored.datasets.map { it.dataset })
            Log.i("BushlineMetadata", "round=$round release=${stored.release.id} count=$size bytes=$bytes " +
                "snapshot=${contents.size} readUs=${ns/1000} allocated=$allocated reuseUs=${same/1000}")
        }
    }
}
