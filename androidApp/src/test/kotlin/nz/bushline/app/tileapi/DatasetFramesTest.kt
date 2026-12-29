package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.HttpResponse
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.download.sha256
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** Files that the server also has as zstd frames. Three files of the dataset are 90 KB or more, so they are kept packed. */
class DatasetFramesTest {
    private val texts = FakeDatasets.all.mapValues { (_, text) -> text + " ".repeat(90_000) } + ("notes" to FakeDatasets.huts)
    private val offline = DownloadTransport { _, _ -> throw IOException("offline") }
    private fun dir() = Files.createTempDirectory("frames").toFile()
    private fun transport(fake: FakeRelease) = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)

    private fun DatasetStore.check() = whole(installed("doc")!!)
    private fun whole(d: DatasetStore.Installed) = texts.forEach { (id, text) -> assertEquals(text, d.read(id).decodeToString()) }
    private fun kept(root: File) = listOf("blocks", "files").flatMap { File(root, it).listFiles().orEmpty().toList() }.map { it.name }.toSet()

    /** A server, its dataset, and what was asked of it since. */
    private inner class Served(frames: Boolean = true) : AutoCloseable {
        val fake = FakeRelease(doc = texts)
        val http = transport(fake)
        val v = MetadataClient(http, dir()).refresh().datasets.single()
        val files = v.dataset.files
        private var before = fake.requestedPaths().size

        init { if (frames) publish() }

        fun publish() = files.forEach { fake.paths[it.zstdUrl] = FakeZstd.frame(texts.getValue(it.id)) }
        fun asked() = fake.requestedPaths().drop(before).also { before += it.size }
        fun store(root: File, on: DownloadTransport = http) = DatasetStore(on, root, zstd = FakeZstd)
        override fun close() = fake.close()
    }

    @Test fun framesAreAskedForAndKeptUnderTheirOwnHash() = Served().use { s ->
        for (whole in listOf(true, false)) {
            val root = dir()
            s.store(root).install(s.v, wholeFiles = whole, accept = ::whole)
            assertEquals("frames and nothing else", s.files.map { it.zstdUrl }, s.asked())
            val wanted = s.files.map { f ->
                val sha = f.content.sha256
                if (f.id == "notes") "$sha.geojson" else if (whole) "doc-$sha.${sha256(s.fake.paths.getValue(f.zstdUrl))}.zst" else "$sha.bsz"
            }
            assertEquals(wanted.toSet(), kept(root))
            s.store(root, offline).run { prune(); check() }
            s.store(root).install(s.v, wholeFiles = whole) {}
            assertEquals("kept files are not fetched again", emptyList<String>(), s.asked())
        }
        s.files.forEach { assertEquals(texts.getValue(it.id), s.store(dir()).verifiedContent(it).decodeToString()) }
        assertEquals(s.files.map { it.zstdUrl }, s.asked())
    }

    @Test fun aServerWithoutFramesIsAskedForTheGzip() = Served(frames = false).use { s ->
        val root = dir()
        s.store(root).install(s.v, wholeFiles = true) {}
        assertEquals(s.files.flatMap { listOf(it.zstdUrl, it.url) }, s.asked())
        assertEquals(3, kept(root).count { it.endsWith(".gz") })
        s.store(root, offline).check()
        assertEquals(texts["tracks"], s.store(root).verifiedContent(s.files.first()).decodeToString())
        assertEquals(listOf(s.files.first().zstdUrl, s.files.first().url), s.asked())
        // Frames that come later change nothing for whoever has the data.
        s.publish()
        s.store(root).run { install(s.v, wholeFiles = true) {}; prune(); check() }
        assertEquals(emptyList<String>(), s.asked())
    }

    @Test fun aFrameThatIsNotTheContentInstallsNothing() = Served().use { s ->
        val f = s.files.first()
        val text = texts.getValue(f.id)
        val good = s.fake.paths.getValue(f.zstdUrl)
        val bad = mapOf(
            "damaged" to good.copyOf().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }, "cut short" to good.copyOf(good.size - 5), "empty" to ByteArray(0),
            "shorter" to FakeZstd.frame(text.dropLast(1)), "longer" to FakeZstd.frame("$text "), "other" to FakeZstd.frame(text.replace("National", "Altered!")),
            "far too long" to ByteArray(text.length + 5000),
        )
        for ((what, frame) in bad) for (whole in listOf(true, false)) {
            s.fake.paths[f.zstdUrl] = frame
            val root = dir()
            val store = s.store(root)
            assertThrows(what, IllegalArgumentException::class.java) { store.install(s.v, wholeFiles = whole) { fail("unverified input") } }
            assertThrows(what, IllegalArgumentException::class.java) { store.verifiedContent(f) }
            assertNull(store.installed("doc"))
            assertEquals("$what: nothing half written", emptySet<String>(), kept(root))
            assertEquals("$what: the gzip is not asked for", listOf(f.zstdUrl, f.zstdUrl), s.asked())
        }
    }

    @Test fun aFailureIsNotAReasonToAskTwice() = Served().use { s ->
        val asked = mutableListOf<String>()
        fun answer(code: Int, sent: InputStream) = object : HttpResponse {
            override val status = code
            override fun header(name: String): String? = null
            override val body = sent
            override fun close() {}
        }
        val broken = object : InputStream() { override fun read(): Int = throw IOException("connection reset") }
        val failures = listOf<() -> HttpResponse>({ throw IOException("no route") }, { answer(200, broken) }, { answer(503, "busy".byteInputStream()) })
        for (failure in failures) {
            val root = dir()
            val store = s.store(root) { path, _ -> asked += path; failure() }
            assertThrows(Exception::class.java) { store.install(s.v, wholeFiles = true) {} }
            assertThrows(Exception::class.java) { store.verifiedContent(s.files.first()) }
            assertEquals(List(2) { s.files.first().zstdUrl }, asked.toList())
            assertEquals(emptySet<String>(), kept(root))
            asked.clear()
        }
    }

    /** Earlier builds, which knew no frames, are the same store without the library. */
    @Test fun whatAnEarlierBuildInstalledStaysInUse() = Served().use { s ->
        for (whole in listOf(true, false)) {
            val root = dir()
            DatasetStore(s.http, root).install(s.v, wholeFiles = whole) {}
            assertEquals("no frames without the library", s.files.map { it.url }, s.asked())
            val before = kept(root)
            s.store(root, offline).run { prune(); check(); install(s.v, wholeFiles = whole) {} }
            assertEquals(before, kept(root))
        }
        val raw = dir()
        DatasetStore(s.http, raw).install(s.v) {}
        File(raw, "blocks").deleteRecursively()
        s.files.forEach { File(raw, "files/${it.content.sha256}.geojson").writeText(texts.getValue(it.id)) }
        s.store(raw, offline).run { prune(); check() }
        assertEquals(4, kept(raw).size)
    }

    @Test fun aFrameIsOfNoUseWithoutTheLibrary() = Served().use { s ->
        val root = dir()
        s.store(root).install(s.v, wholeFiles = true) {}
        s.asked()
        assertThrows(IllegalArgumentException::class.java) { DatasetStore(offline, root).installed("doc")!!.read("tracks") }
        DatasetStore(s.http, root).install(s.v, wholeFiles = true) {}
        assertEquals(s.files.filter { it.id != "notes" }.map { it.url }, s.asked())
        DatasetStore(offline, root).check()
    }

    @Test fun aKeptFrameThatIsDamagedIsFetchedAgain() = Served().use { s ->
        val root = dir()
        val path = s.store(root).install(s.v, wholeFiles = true) { it.files.getValue("tracks") }
        path.writeBytes(path.readBytes().also { it[20] = (it[20] + 1).toByte() })
        s.asked()
        assertThrows(IllegalArgumentException::class.java) { s.store(root, offline).installed("doc") }
        s.store(root).install(s.v, wholeFiles = true) {}
        assertEquals(listOf(s.files.first().zstdUrl), s.asked())
        s.store(root, offline).check()
    }

    @Test fun pruneKeepsFramesInUseAndNoOthers() = Served().use { s ->
        val root = dir()
        val store = s.store(root)
        fun stale() = listOf("doc-${"0".repeat(64)}.${"1".repeat(64)}.zst", "guide-${s.files.first().content.sha256}.${"1".repeat(64)}.zst")
            .map { File(root, "blocks/$it").apply { writeText("x") } }
        store.install(s.v, wholeFiles = true) {
            val old = stale()
            val other = File(root, "blocks/${it.files.getValue("huts").name}~1~part").apply { writeText("x") }
            store.prune()
            assertTrue("an install's own files stay while it runs", other.exists() && it.files.values.all(File::exists))
            assertTrue(old.none(File::exists))
        }
        val old = stale()
        store.prune()
        assertTrue(old.none(File::exists))
        assertEquals("a partial download goes once its install is over", 4, kept(root).size)
        store.check()
    }
}
