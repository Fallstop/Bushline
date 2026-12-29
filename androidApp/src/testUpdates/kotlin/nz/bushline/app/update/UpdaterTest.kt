package nz.bushline.app.update

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import nz.bushline.app.download.sha256
import nz.bushline.app.tileapi.NetStatus
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class UpdaterTest {
    @get:Rule val folder = TemporaryFolder()
    private val apk = ByteArray(1_000_000) { (it * 31).toByte() }
    private var tag = "v0.1.0-build.12"
    private var served = apk
    private var status = 200
    private val asked = mutableListOf<RecordedRequest>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                if (request.path == "/releases") return MockResponse().setResponseCode(status).setBody("[${release()}]")
                val from = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-").matchEntire(it)!!.groupValues[1].toInt() }
                    ?: return MockResponse().setBody(Buffer().write(served))
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-${served.size - 1}/${served.size}")
                    .setBody(Buffer().write(served, from, served.size - from))
            }
        }
        start()
    }
    private val files = server.url("/files/").toString()

    private fun release(digest: String = "sha256:${sha256(apk)}", at: String = files) = """{"tag_name":"$tag","html_url":"https://github.test/$tag","assets":[
        {"name":"SHA256SUMS","size":92,"digest":"sha256:00","browser_download_url":"${at}sums"},
        {"name":"bushline.apk","size":${apk.size},"digest":"$digest","browser_download_url":"${at}bushline.apk"}]}"""

    private val memory = object : UpdateMemory {
        override var automatic = true
        override var checkedAt: Long? = null
        override var release: AppRelease? = null
        override var announced = 0
        override var refused = 0
    }
    private val net = MutableStateFlow(NetStatus(online = true, unmetered = true))
    private var walking = false
    private var problem: UpdateProblem? = null
    private var failure: IOException? = null
    private val installed = mutableListOf<ByteArray>()
    private val announced = mutableListOf<Int>()
    private var time = 1_000_000_000L
    private val http = OkHttpClient()
    private val releases = GitHubReleases({ http }, server.url("/releases").toString(), files)
    private val dir by lazy { File(folder.root, "update") }

    @After fun close() = server.shutdown()

    private fun TestScope.updater(): Updater {
        val main = UnconfinedTestDispatcher(testScheduler)
        return Updater(10011, memory, releases, UpdateFiles(dir, { http }), object : UpdateInstaller {
            override fun problem(file: File, release: AppRelease) = problem
            override fun install(file: File) { failure?.let { throw it }; installed += file.readBytes() }
        }, backgroundScope, main, net, { walking }, { announced += it.code }, { time }).also { it.start() }
    }

    private fun paths() = asked.map { it.path!!.substringAfterLast('/') }

    @Test fun `a newer release is fetched on an unmetered network, told of once and installed when asked`() = runTest(UnconfinedTestDispatcher()) {
        val updater = updater()
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
        assertEquals("0.1.0 (12)", updater.state.value.release!!.name)
        assertEquals(listOf(10012), announced)
        assertEquals(0, installed.size)
        updater.install()
        assertArrayEquals(apk, installed.single())
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
        // The next start finds it on the phone, and asks GitHub nothing for a day.
        assertEquals(UpdatePhase.Ready, updater().state.value.phase)
        assertEquals(listOf("releases", "bushline.apk"), paths())
        assertEquals(listOf(10012), announced)
        time += 24 * 60 * 60_000L
        assertEquals(UpdatePhase.Ready, updater().state.value.phase)
        assertEquals(listOf("releases", "bushline.apk", "releases"), paths())
    }

    @Test fun `mobile data is only used when asked for`() = runTest(UnconfinedTestDispatcher()) {
        net.value = NetStatus(online = true, unmetered = false)
        val updater = updater()
        assertEquals(UpdatePhase.Idle, updater.state.value.phase)
        assertEquals(12, updater.state.value.release!!.build)
        assertEquals(listOf("releases"), paths())
        updater.download()
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
        assertEquals(emptyList<Int>(), announced)
    }

    @Test fun `joining Wi-Fi fetches what was waiting`() = runTest(UnconfinedTestDispatcher()) {
        net.value = NetStatus(online = true, unmetered = false)
        val updater = updater()
        net.value = NetStatus(online = true, unmetered = true)
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
    }

    @Test fun `nothing is installed during a walk`() = runTest(UnconfinedTestDispatcher()) {
        val updater = updater()
        walking = true
        updater.install()
        assertEquals(0, installed.size)
    }

    @Test fun `turned off, it asks nothing until the user does`() = runTest(UnconfinedTestDispatcher()) {
        memory.automatic = false
        val updater = updater()
        assertEquals(emptyList<String>(), paths())
        updater.check()
        assertEquals(listOf("releases"), paths())
        assertEquals(12, updater.state.value.release!!.build)
        assertEquals(UpdatePhase.Idle, updater.state.value.phase)
    }

    @Test fun `the same or an older release is no update, and the installed one's file goes`() = runTest(UnconfinedTestDispatcher()) {
        dir.mkdirs()
        File(dir, "10011.apk").writeBytes(apk)
        for (t in listOf("v0.1.0-build.11", "v0.1.0-build.9", "v0.0.9-build.99")) {
            tag = t
            memory.checkedAt = null
            val updater = updater()
            assertNull(updater.state.value.release)
            assertEquals(time, updater.state.value.checkedAt)
        }
        assertEquals(0, dir.listFiles()!!.size)
        assertEquals(setOf("releases"), paths().toSet())
    }

    @Test fun `a cut off download goes on where it stopped`() = runTest(UnconfinedTestDispatcher()) {
        memory.release = releases.newest("[${release()}]")
        dir.mkdirs()
        File(dir, "10012.part").writeBytes(apk.copyOf(400_000))
        val updater = updater()
        assertEquals("bytes=400000-", asked.last().getHeader("Range"))
        updater.install()
        assertArrayEquals(apk, installed.single())
    }

    @Test fun `a file that is not the published one is deleted and not fetched again by itself`() = runTest(UnconfinedTestDispatcher()) {
        served = apk.clone().also { it[5]++ }
        val updater = updater()
        assertEquals(UpdateProblem.File, updater.state.value.problem)
        assertEquals(0, dir.listFiles()!!.size)
        updater().proceed()
        assertEquals(1, paths().count { it == "bushline.apk" })
        served = apk
        updater.download()
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
    }

    @Test fun `an app signed by another key is refused`() = runTest(UnconfinedTestDispatcher()) {
        problem = UpdateProblem.Signature
        val updater = updater()
        assertEquals(UpdateProblem.Signature, updater.state.value.problem)
        assertEquals(UpdatePhase.Idle, updater.state.value.phase)
        assertEquals(0, dir.listFiles()!!.size)
        assertEquals(emptyList<Int>(), announced)
    }

    @Test fun `why Android did not take the file is told, and it can be tried again`() = runTest(UnconfinedTestDispatcher()) {
        val updater = updater()
        for ((thrown, told) in listOf(UpdateFiles.NoSpace() to UpdateProblem.Space, IOException() to UpdateProblem.Install, null to null)) {
            failure = thrown
            updater.install()
            assertEquals(told, updater.state.value.problem)
            assertEquals(UpdatePhase.Ready, updater.state.value.phase)
        }
        assertArrayEquals(apk, installed.single())
    }

    @Test fun `GitHub not answering is told only to who asked, and tried again later`() = runTest(UnconfinedTestDispatcher()) {
        status = 403
        val updater = updater()
        assertNull(updater.state.value.problem)
        updater.proceed()
        assertEquals(1, asked.size)
        updater.check()
        assertEquals(UpdateProblem.Check, updater.state.value.problem)
        status = 200
        time += 16 * 60_000L
        updater.proceed()
        assertEquals(UpdatePhase.Ready, updater.state.value.phase)
    }

    @Test fun `there must be room for the file and Android's copy of it`() {
        val one = releases.newest("[${release()}]")
        assertThrows(UpdateFiles.NoSpace::class.java) { UpdateFiles(dir, { http }) { apk.size * 2L - 1 }.download(one) {} }
        assertArrayEquals(apk, UpdateFiles(dir, { http }) { apk.size * 2L }.download(one) {}.readBytes())
    }

    @Test fun `the newest build is taken, a pre-release too, and only one of Bushline's own`() {
        val good = release()
        val next = good.replace(tag, "v0.1.0-build.13").replaceFirst("{", """{"prerelease":true,""")
        assertEquals(1020304, releases.newest("[${good.replace(tag, "v1.2.3-build.4")}]").code)
        assertEquals(10013, releases.newest("[$good,$next]").code)
        for (bad in listOf(
            good.replace(tag, "data-2026.11"), next.replace("sha256:${sha256(apk)}", "null"), next.replace(files, "https://elsewhere.test/"),
            next.replace(".apk\"", ".zip\""), next.replace("SHA256SUMS", "second.apk"), "[]",
        )) {
            assertEquals(10012, releases.newest("[$bad,$good]").code)
            assertThrows(IOException::class.java) { releases.newest("[$bad]") }
        }
        for (bad in listOf("[]", good, "<html>")) assertThrows(IOException::class.java) { releases.newest(bad) }
    }
}
