package nz.bushline.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.library.RouteFiles
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.GpxResult
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.LibraryCodec
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random
import kotlin.system.measureNanoTime

/** Opt-in paired measurements on synthetic data, always outside the user's Library. */
@RunWith(AndroidJUnit4::class)
class LibraryPerformanceTest {
    @Test fun timedTrack() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineLibraryPerformance") == "true")
        measureTrack("smooth")
        measureTrack("irregular")
    }

    private fun measureTrack(sample: String) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "library-test").toFile()
        try {
            val line = if (sample == "irregular") irregularTrack() else List(90_000) { i ->
                Pt(-(410000000 + i) / 1e7, (1730000000L + i * 7 % 16384) / 1e7,
                    (i % 5499) / 10.0, 1_790_000_000_000L + i * 1000)
            }
            val route = ImportDraft.route("r", "Tūī", listOf(line.take(45_000), line.drop(45_000)),
                ImportedFrom("tūī.gpx", "test", 120), 123).copy(pointNames = mapOf(0 to "Hut"))
            val library = LibraryFile(routes = listOf(route))
            val place = SavedPlace("p", "Camp", line.first(), createdMillis = 123)
            val index = File(dir, "library.json")
            val output = File(dir, "out.gpx")
            val old = File(dir, "old.json")
            val files = RouteFiles(dir)
            fun writeOld(f: LibraryFile) = old.outputStream().use { it.write(LibraryCodec.encode(f).encodeToByteArray()); it.fd.sync() }

            repeat(4) { i ->
                lateinit var catalog: LibraryFile
                lateinit var full: SavedRoute
                val oldSave = measureNanoTime { writeOld(library) }
                val oldRead = measureNanoTime { check(LibraryCodec.decode(old.readText()).routes.size == 1) }
                val oldEdit = measureNanoTime { writeOld(library.copy(places = listOf(place))) }
                files.write(LibraryFile())
                val newSave = measureNanoTime { files.write(library) }
                val newRead = measureNanoTime { catalog = files.read() }
                val edit = measureNanoTime { files.write(catalog.copy(places = listOf(place))) }
                val row = catalog.routes.single()
                val expanded = measureNanoTime { full = files.open(row) }
                assertEquals(route, full)
                Log.i("BushlineLibrary", "sample=$sample run=$i old=${old.length()} index=${index.length()} packed=${row.archive!!.bytes} " +
                    "saveMs=${oldSave / 1e6},${newSave / 1e6} readMs=${oldRead / 1e6},${newRead / 1e6} " +
                    "editMs=${oldEdit / 1e6},${edit / 1e6} openMs=${expanded / 1e6}")
                if (i == 3) {
                    val write = measureNanoTime {
                        output.bufferedWriter(bufferSize = 32 * 1024).use { Exchange.writeRoute(full, it) }
                    }
                    val result = GpxReader.read(output.readBytes()) as GpxResult.Read
                    val exported = result.file.lines.single()
                    assertEquals(2, exported.segments.size)
                    assertEquals(90_000, exported.pointCount)
                    assertEquals(line, exported.segments.flatten())
                    Log.i("BushlineLibrary", "sample=$sample exportMs=${write / 1e6} gpxBytes=${output.length()}")
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // A deterministic noisy walk with changing pace, fix interval and altitude. Keep it
    // within GPX export precision so a full round trip can check every sample.
    private fun irregularTrack(): List<Pt> {
        val rng = Random(20261212)
        var lat = -410_000_000
        var lon = 1_730_000_000
        var height = 7_000
        var time = 1_790_000_000_000L
        return List(90_000) {
            val interval = rng.nextInt(500, 12_000)
            time += interval
            lat += rng.nextInt(-280, 281) + interval / 15
            lon += rng.nextInt(-520, 521)
            height += rng.nextInt(-14, 15)
            Pt(lat / 1e7, lon / 1e7, height / 10.0, time)
        }
    }
}
