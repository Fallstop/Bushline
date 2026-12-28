package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.download.WaitingForUnmetered
import nz.bushline.app.download.sha256
import nz.bushline.app.topo.LocalTopo
import nz.bushline.app.topo.TopoPacks
import nz.bushline.app.topo.TopoPins
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WatchBaseTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = File(tmp.root, "watch")
    private val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val place = TileKey(3, 130, 130)
    private val old = TestPack.of(mapOf(place to byteArrayOf(1)), built = "2026-12-01")
    private val next = TestPack.of(mapOf(place to byteArrayOf(2)), built = "2026-12-28")
    /** What the server has now. */
    @Volatile private var pointer = """{"schemaVersion":1}"""
    /** Called when it has said so. */
    @Volatile private var asked = {}
    private val served = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (val path = request.path!!) {
                "/topo/watch.json" -> MockResponse().setBody(pointer).also { asked() }
                else -> served[path]?.let { MockResponse().setBody(Buffer().write(it)) } ?: MockResponse().setResponseCode(404)
            }
        }
    }
    private val origin get() = server.url("/").toString().dropLast(1)

    private fun name(pack: ByteArray) = "nz-watch-base-20261228-${sha256(pack).take(12)}.tpk"
    private fun serve(pack: ByteArray, body: ByteArray = pack) {
        val url = "/topo/${name(pack)}"
        served[url] = body
        pointer = """{"schemaVersion":1,"map":{"url":"/topo/nz-watch-map.tpk","bytes":1,"sha256":"","headBytes":1},
            "base":{"url":"$url","bytes":${pack.size},"sha256":"${sha256(pack)}","headBytes":${TestPack.headBytes(pack)}}}"""
    }
    private fun base(wifi: () -> Boolean = { true }, online: () -> Boolean = { true }, whole: () -> OkHttpClient = { client }) =
        WatchBase(root, origin, { client }, scope, whole, connected = online, unmetered = wifi).also { it.start() }
    private fun WatchBase.wait(pack: ByteArray?) = runBlocking { withTimeout(5000) { held.first { it != null && it.pack?.name == pack?.let(::name) }!!.pack } }
    private fun requests() = generateSequence { server.takeRequest(150, TimeUnit.MILLISECONDS)?.path?.substringAfterLast('/') }.toList()
    private fun files() = root.list().orEmpty().toSet()

    @After fun stop() { scope.cancel(); server.shutdown() }

    @Test fun fetchesNothingUntilAWatchAppHasSpokenAndThenKeepsItForGood() {
        serve(old)
        val first = base()
        first.wait(null)
        first.refresh(); first.tryAgain(); first.keepAll()
        assertEquals(emptyList<String>(), requests())
        first.met()
        val pack = first.wait(old)!!
        assertArrayEquals(byteArrayOf(1), pack.tile(32, place.x, place.y))
        assertEquals(listOf("watch.json", name(old)), requests())
        assertEquals(setOf("met", "watch.json", name(old)), files())
        // Another process, with no signal.
        assertNotNull(base(online = { false }).wait(old))
        assertEquals(emptyList<String>(), requests())
        // And one with it only asks whether there is a newer one.
        base().wait(old)
        assertEquals(listOf("watch.json"), requests())
    }

    @Test fun aServerWithoutTheFileIsNoFault() {
        val base = base()
        base.met()
        assertEquals(listOf("watch.json"), requests())
        assertNull(base.wait(null))
        base.tryAgain()
        assertEquals(emptyList<String>(), requests())
        serve(old)
        base.refresh()
        base.wait(old)
    }

    @Test fun onAMeteredNetworkItWaitsForAnotherOrForAnAreaToBeKept() {
        serve(old)
        val wifi = AtomicBoolean()
        val base = base(wifi::get)
        base.met()
        assertEquals(listOf("watch.json"), requests())
        base.tryAgain()
        assertEquals(emptyList<String>(), requests())
        wifi.set(true)
        base.tryAgain()
        base.wait(old)
        assertEquals(listOf(name(old)), requests())
        wifi.set(false)
        serve(next)
        base.refresh()
        assertEquals(listOf("watch.json"), requests())
        base.keepAll()
        base.wait(next)
        assertEquals(setOf("met", "watch.json", name(next)), files())
    }

    @Test fun theUsersWishForUnmeteredNetworksHoldsForItToo() {
        serve(old)
        val allowed = AtomicBoolean()
        val base = base(whole = { if (allowed.get()) client else throw WaitingForUnmetered() })
        base.met()
        assertEquals(listOf("watch.json"), requests())
        assertNull(base.wait(null))
        allowed.set(true)
        base.tryAgain()
        base.wait(old)
    }

    @Test fun aBadDownloadNeverTakesThePlaceOfTheLast() {
        serve(old)
        val base = base()
        base.met()
        base.wait(old)
        val heights = TestPack.of(mapOf(place to byteArrayOf(3)), what = "heights")
        requests()
        for ((pack, body) in listOf(next to next.copyOf(next.size / 2), next to next.copyOf().also { it[next.size - 1] = 9 }, next to next + 1, heights to heights)) {
            serve(pack, body)
            base.refresh()
            assertEquals(listOf("watch.json", name(pack)), requests())
            assertArrayEquals(byteArrayOf(1), base.wait(old)!!.tile(32, place.x, place.y))
            assertEquals(setOf("met", "watch.json", name(old)), files())
        }
        serve(next)
        // The last try failed, so any change of the network is reason enough for another.
        base.tryAgain()
        assertArrayEquals(byteArrayOf(2), base.wait(next)!!.tile(32, place.x, place.y))
        assertEquals(setOf("met", "watch.json", name(next)), files())
    }

    @Test fun aFileThatIsNewWhileTheServerIsAskedIsFetchedToo() {
        serve(old)
        val base = base()
        asked = { asked = {}; serve(next); base.refresh() }
        base.met()
        base.wait(next)
        assertEquals(setOf("met", "watch.json", name(next)), files())
    }

    @Test fun whatAProcessThatEndedHalfwayLeftIsDeleted() {
        serve(old)
        base().also { it.met(); it.wait(old) }
        val left = listOf(name(next), name(next) + ".part").map { File(root, it).apply { writeBytes(next) } }
        base(online = { false }).wait(old)
        runBlocking { withTimeout(5000) { while (left.any(File::exists)) delay(5) } }
        assertEquals(setOf("met", "watch.json", name(old)), files())
    }

    @Test fun aFileCutShortIsFetchedAgain() {
        serve(old)
        base().also { it.met(); it.wait(old) }
        File(root, name(old)).writeBytes(old.copyOf(100))
        assertNull(base(online = { false }).wait(null))
        assertNotNull(base().wait(old))
    }

    @Test fun onlyAnAddressOfItsOwnKindIsFollowed() {
        val good = """"url":"/topo/a.tpk","bytes":3000,"sha256":"${"0".repeat(64)}","headBytes":2000"""
        assertEquals("a.tpk", WatchFiles.address("""{"base":{$good}}""")!!.name)
        assertEquals(WatchFiles.address("""{"base":{$good}}"""), WatchFiles.address(WatchFiles.address("""{"base":{$good}}""")!!.json))
        assertNull(WatchFiles.address("""{"map":{$good}}"""))
        for ((from, to) in listOf("/topo/a.tpk" to "https://example.org/topo/a.tpk", "/topo/a.tpk" to "/topo/../a.tpk", "3000" to "1000", "3000" to "999999999999",
            "2000" to "99999999", "00000000" to "zz", "\"headBytes\":2000" to "\"other\":1")) {
            assertThrows("$to", IOException::class.java) { WatchFiles.address("""{"base":{${good.replaceFirst(from, to)}}}""") }
        }
    }

    private fun host(base: WatchBase): WatchHost {
        val pins = TopoPins(File(tmp.root, "pins"))
        return WatchHost(root, base, LocalTopo(TopoPacks(tmp.root, tmp.root, null, { client }, scope, pins = pins), pins), scope) { Sent.FAILED }
    }

    @Test fun aRefusalIsRememberedUntilThePebbleAppLetsUsSpeak() {
        val base = base()
        host(base).run {
            recall()
            assertFalse(refused.value)
            allowed(false)
            assertTrue(refused.value)
        }
        assertFalse("nobody has spoken yet", "met" in files())
        host(base).run {
            recall()
            assertTrue(refused.value)
            allowed(true)
            assertFalse(refused.value)
            recall()
            assertFalse(refused.value)
        }
        assertEquals(setOf("met"), files())
        // The answer can be here before the file of the last one has been read.
        File(root, "refused").createNewFile()
        host(base).run {
            allowed(true)
            recall()
            assertFalse(refused.value)
        }
        assertEquals(setOf("met"), files())
    }
}
