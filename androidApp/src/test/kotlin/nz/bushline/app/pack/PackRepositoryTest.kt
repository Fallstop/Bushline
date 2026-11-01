package nz.bushline.app.pack

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStore
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.pack.PackManifest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

class PackRepositoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val main = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher())
    private val bundled = InstalledPack(
        PackManifest.parse("""{"manifestVersion":1,"packId":"bundled","revision":"b1","coverageLabel":"Bundled","bbox":[173,-41,174,-40],"components":[]}"""),
        emptyMap(), DocFeatures.parseTracks("{}"), emptyList(),
    )
    private val prefs = object : SelectionPrefs {
        var v: String? = null
        override fun load() = v
        override fun save(value: String) { v = value }
    }

    private fun repo(server: FakePackServer?, renderable: Boolean = true, dir: File = File(temp.root, "store")) = PackRepository(
        scope = main, storeDir = dir,
        server = PackServer(null).apply { server?.let { replaceForTest(it) } },
        catalogueLoader = server?.let { fake -> { fake.packs.map { it.manifest } } },
        bundledInstaller = { PackState.Ready(bundled) },
        assetExists = { true }, prefs = prefs,
        io = Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
        openStore = { d, t -> DownloadStore(d, t, safetyReserveBytes = 0) },
        readiness = { if (renderable) Readiness.READY else Readiness(false, listOf("untested")) },
    ).also { it.start() }

    private fun <T> wait(block: suspend () -> T): T = runBlocking { withTimeout(20_000) { block() } }
    private fun PackRepository.until(p: (LibraryState) -> Boolean): LibraryState = try { wait { library.first(p) } }
        catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Timed out; last state ${library.value}", e) }
    private fun PackRepository.mapOrigin(): PackOrigin? = (map.value as? MapPackState.Ready)?.handle?.pack?.origin
    private fun PackRepository.catalogue(): AvailablePack {
        checkCatalogue()
        return (until { it.catalogue is CatalogueState.Loaded }.catalogue as CatalogueState.Loaded).packs.single()
    }

    @Test fun downloadVerifiesShowsOnMapAndDeleteFreesOnlyAfterTheMapLetsGo() {
        val pack = TestPack()
        val r = repo(FakePackServer(pack))
        r.until { it.store == StoreStatus.Ready }
        wait { r.map.first { it is MapPackState.Ready } }
        assertEquals(PackOrigin.Bundled, r.mapOrigin())
        r.download(r.catalogue().manifest)
        val done = r.until { s -> s.downloaded.any { it.packId == pack.id } && s.jobs.isEmpty() }
        assertEquals(pack.manifest.totalUniqueBytes, done.usage!!.uniqueObjectBytes)

        r.select(MapSource.Downloaded(pack.id))
        wait { r.map.first { (it as? MapPackState.Ready)?.handle?.pack?.origin == PackOrigin.Downloaded("r1") } }
        val handle = r.currentHandle()!!
        assertTrue(handle.retain()) // the map view now holds it
        assertEquals("Test Track", handle.pack.tracks.single().name)
        assertTrue(handle.pack.coverage.isKnown("topo"))
        val vector = handle.pack.file("vector")

        r.delete(pack.id)
        r.until { it.downloaded.isEmpty() }
        wait { r.map.first { (it as? MapPackState.Ready)?.handle?.pack?.origin == PackOrigin.Bundled } }
        assertTrue("leased file must survive while the map reads it", vector.exists())
        handle.release() // map view destroyed
        r.until { it.usage?.uniqueObjectBytes == 0L }
        assertFalse(vector.exists())
        assertEquals("bundled", prefs.v)
    }

    @Test fun pauseSurvivesProcessDeathAndResumesOnlyWhenAsked() {
        val pack = TestPack()
        val server = FakePackServer(pack)
        val dir = File(temp.root, "store")
        val first = repo(server, dir = dir)
        first.until { it.store == StoreStatus.Ready }
        server.onChunk = { pos -> if (pos > 1_200_000) first.pause(pack.id) }
        first.download(first.catalogue().manifest)
        val paused = first.until { s -> s.jobs.any { !it.live && it.state == DownloadState.PAUSED } }.jobs.single()
        assertTrue(paused.durableBytes in 1L until pack.manifest.totalUniqueBytes)
        server.onChunk = {}
        wait { first.closeForTest() }

        val requestsBefore = server.requests.size
        val second = repo(server, dir = dir)
        val restored = second.until { it.store == StoreStatus.Ready && it.jobs.isNotEmpty() }.jobs.single()
        assertEquals(DownloadState.PAUSED, restored.state)
        assertFalse(restored.live)
        assertEquals(paused.durableBytes, restored.durableBytes)
        assertEquals("no automatic resume after recreation", requestsBefore, server.requests.size)
        second.resume(pack.id)
        second.until { s -> s.downloaded.any { it.packId == pack.id } && s.jobs.isEmpty() }
    }

    @Test fun cancelKeepsPartialDataUntilDiscarded() {
        val pack = TestPack()
        val server = FakePackServer(pack)
        val r = repo(server)
        r.until { it.store == StoreStatus.Ready }
        server.onChunk = { pos -> if (pos > 1_200_000) r.cancel(pack.id) }
        r.download(r.catalogue().manifest)
        val s = r.until { st -> st.jobs.any { it.state == DownloadState.CANCELLED && !it.live } }
        assertTrue(s.usage!!.partialBytes > 0)
        r.discard(pack.id)
        val after = r.until { it.jobs.isEmpty() }
        assertEquals(0L, after.usage!!.partialBytes)
    }

    @Test fun networkFailureIsReportedPlainlyAndRetryCompletes() {
        val pack = TestPack()
        val server = FakePackServer(pack)
        val r = repo(server)
        r.until { it.store == StoreStatus.Ready }
        val available = r.catalogue()
        server.failObjects = true
        r.download(available.manifest)
        val failed = r.until { s -> s.jobs.any { it.state == DownloadState.FAILED && !it.live } }.jobs.single()
        assertEquals("Couldn't reach the pack server. Check your connection and try again.", failed.message)
        server.failObjects = false
        r.resume(pack.id)
        r.until { st -> st.downloaded.isNotEmpty() && st.jobs.isEmpty() }
    }

    @Test fun failedUpdateKeepsTheShownRevisionAndASuccessfulOneReplacesIt() {
        val r1 = TestPack(revision = "r1")
        val r2 = TestPack(revision = "r2")
        val server = FakePackServer(r1)
        val r = repo(server)
        r.until { it.store == StoreStatus.Ready }
        r.download(r.catalogue().manifest)
        r.until { it.downloaded.isNotEmpty() && it.jobs.isEmpty() }
        r.select(MapSource.Downloaded(r1.id))
        wait { r.map.first { (it as? MapPackState.Ready)?.handle?.pack?.origin == PackOrigin.Downloaded("r1") } }
        val old = r.currentHandle()!!.also { assertTrue(it.retain()) }

        server.packs = listOf(r2)
        server.corrupt = r2.manifest.components.single { it.id == "vector" }.objectRef.url // topo is shared with r1
        r.download(r.catalogue().manifest)
        val failed = r.until { s -> s.jobs.any { it.state == DownloadState.FAILED } }
        assertEquals("r1", failed.downloaded.single().revision)
        assertSame(old, r.currentHandle())

        server.corrupt = null
        r.resume(r2.id)
        wait { r.map.first { (it as? MapPackState.Ready)?.handle?.pack?.origin == PackOrigin.Downloaded("r2") } }
        val oldVector = old.pack.file("vector")
        assertTrue(oldVector.exists())
        old.release()
        r.until { it.usage?.uniqueObjectBytes == r2.manifest.totalUniqueBytes }
        assertFalse(oldVector.exists())
    }

    @Test fun unsupportedPackIsListedButNeverDownloaded() {
        val server = FakePackServer(TestPack())
        val r = repo(server, renderable = false)
        r.until { it.store == StoreStatus.Ready }
        val a = r.catalogue()
        assertFalse(a.readiness.renderable)
        val before = server.requests.size
        r.download(a.manifest)
        Thread.sleep(200)
        assertEquals(before, server.requests.size)
        assertTrue(r.library.value.jobs.isEmpty())
    }

    @Test fun noConfiguredServerMeansDownloadsUnavailableWhileTheBundledMapWorks() {
        val r = repo(null)
        r.until { it.store == StoreStatus.Ready }
        r.checkCatalogue()
        assertEquals(CatalogueState.NotConfigured, r.library.value.catalogue)
        wait { r.map.first { it is MapPackState.Ready } }
        assertEquals(PackOrigin.Bundled, r.mapOrigin())
    }

    @Test fun originMustBeBareHttps() {
        assertTrue(PackServer.isAcceptableOrigin("https://maps.example.nz"))
        assertTrue(PackServer.isAcceptableOrigin("https://maps.example.nz:8443/"))
        listOf("http://maps.example.nz", "https://user:pw@maps.example.nz", "https://maps.example.nz/v1", "https://maps.example.nz/?token=x", "ftp://x")
            .forEach { assertFalse(it, PackServer.isAcceptableOrigin(it)) }
        assertFalse(PackServer(null).configured)
        assertFalse(PackServer("").configured)
        assertThrows(IllegalArgumentException::class.java) { PackServer("http://maps.example.nz") }
    }
}
