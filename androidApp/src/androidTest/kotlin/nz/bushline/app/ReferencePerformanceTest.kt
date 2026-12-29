package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.doc.DocGuideRepository
import nz.bushline.app.doc.DocRepository
import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.HttpResponse
import nz.bushline.app.download.sha256
import nz.bushline.app.search.PlaceFile
import nz.bushline.app.tileapi.DatasetStore
import nz.bushline.app.tileapi.VerifiedDataset
import nz.bushline.shared.doc.DocGuideFiles
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.Dataset
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream

/**
 * Opt in with bushlineReferencePerformance=true and the reference/ assets from the release under test.
 * Replay the published object bytes, never the network. ART reports process-wide allocations.
 */
@RunWith(AndroidJUnit4::class)
class ReferencePerformanceTest {
    @Test fun readReferenceFiles() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineReferencePerformance") == "true")
        val root = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val dir = Files.createTempDirectory(root.toPath(), "reference-test").toFile()
        try {
            compare(dir, PlaceFile(File(root, "place-names.gz")))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun compare(dir: File, names: PlaceFile) {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        fun descriptor(id: String): VerifiedDataset {
            val bytes = assets.open("reference/$id.json").use { it.readBytes() }
            return VerifiedDataset(Dataset.parse(bytes, id, sha256(bytes)), bytes)
        }
        val source = DownloadTransport { path, _ ->
            object : HttpResponse {
                override val status = 200
                override fun header(name: String): String? = null
                override val body = assets.open("reference/${path.substringAfterLast('/').substringBefore('.')}")
                override fun close() = body.close()
            }
        }
        val store = DatasetStore(source, dir)
        val offline = DatasetStore(DownloadTransport { _, _ -> error("offline") }, dir)
        fun fresh(v: VerifiedDataset, whole: Boolean): DatasetStore.Installed {
            val start = System.nanoTime()
            store.install(v, wholeFiles = whole) { data ->
                val installed = System.nanoTime()
                if (whole) DocRepository.snapshot(data) else DocGuideRepository.guide(data)
                Log.i("BushlineRef", "dataset=${v.dataset.id} installUs=${(installed - start)/1000} " +
                    "firstParseUs=${(System.nanoTime()-installed)/1000}")
            }
            return checkNotNull(offline.installed(v.dataset.id))
        }
        val atlas = fresh(descriptor("doc"), true)
        val handbook = fresh(descriptor("doc-guide"), false)
        offline.prune()
        fun original(current: DatasetStore.Installed): DatasetStore.Installed {
            val d = current.dataset
            val files = d.files.associate { f ->
                val file = File(dir, "${d.id}-${f.id}.geojson")
                val plain = source.get(f.url, emptyMap()).use { GZIPInputStream(it.body, 65536).use { input -> input.readBytes() } }
                file.writeBytes(plain)
                check(sha256(plain) == f.content.sha256 && plain.contentEquals(current.read(f.id)))
                Log.i("BushlineRef", "file=${file.name} original=${plain.size} bytes=${current.files.getValue(f.id).length()}")
                f.id to file
            }
            return DatasetStore.Installed(d, files, null, nz.bushline.app.topo.ZstdNative)
        }
        val nationwide = original(atlas)
        val entries = original(handbook)
        val doc = DocRepository.snapshot(nationwide)
        val guide = DocGuideRepository.guide(entries)
        val indexed = DocGuideRepository.guide(handbook)
        check(indexed.walks == guide.walks && guide.alertsAsOf == indexed.alertsAsOf)
        val ids = entries.files.keys.filter { it != "alerts" }.flatMap { name ->
            DocGuideFiles.index(entries.read(name)).map { it.id }
        }
        for (id in ids) {
            check(guide.ref(id) == indexed.ref(id) && guide.alerts(id) == indexed.alerts(id))
            check(guide.entry(id) == indexed.entry(id) && guide.line(id) == indexed.line(id))
        }
        Log.i("BushlineRef", "checked=${ids.size} atlasIndex=${atlas.index!!.file.length()} guideIndex=${handbook.index!!.file.length()}")
        val milford = guide.walks.first { it.name == "Milford Track" }
        val pieces = guide.line(milford.id)
        val stops = doc.stops.along(pieces, 400.0)
        val position = stops.first().place.position
        val longLine = listOf(List(100_000) { i ->
            LatLon(position.lat + (i - 50_000) * .00001, position.lon + .001 * kotlin.math.sin(i * .001))
        })
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
        fun <T> sample(stage: String, read: () -> T, validate: (T) -> Int) {
            repeat(2) { validate(read()) }
            repeat(9) { round ->
                val before = allocated()
                val t = System.nanoTime()
                val value = read()
                val ns = System.nanoTime() - t
                val bytes = allocated() - before
                val count = validate(value)
                Log.i("BushlineRef", "stage=$stage round=$round count=$count readUs=${ns/1000} allocated=$bytes")
            }
        }
        for ((name, data) in listOf("docPlain" to nationwide, "doc" to atlas)) {
            sample(name, { DocRepository.snapshot(data) }) {
                check(doc.tracks == it.tracks && doc.huts == it.huts && doc.campsites == it.campsites)
                it.tracks.size + it.huts.size + it.campsites.size
            }
        }
        for ((name, data) in listOf("guide" to handbook, "guidePlain" to entries)) {
            sample(name, { DocGuideRepository.guide(data) }) {
                check(it.walks == guide.walks && it.line(milford.id) == pieces)
                it.walks.size
            }
        }
        sample("verify", {
            listOf("doc", "doc-guide").sumOf { checkNotNull(offline.installed(it)).files.size }
        }) { check(it == atlas.files.size + handbook.files.size); it }
        val entry = guide.entry(milford.id)!!
        sample("entry", { indexed.entry(milford.id) }) { check(it == entry); 1 }
        if (names.revision() != null) sample("places", { names.load()!! }) { it.index.size }
        sample("milfordStops", { doc.stops.along(pieces, 400.0) }) {
            check(it == stops)
            it.size
        }
        sample("longStops", { doc.stops.along(longLine, 400.0) }) {
            check(it.any { stop -> stop.place.position == position })
            it.size
        }
    }
}
