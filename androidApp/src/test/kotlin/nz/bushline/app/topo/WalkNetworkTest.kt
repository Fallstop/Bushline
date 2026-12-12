package nz.bushline.app.topo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import nz.bushline.app.download.sha256
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

class WalkNetworkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root get() = tmp.root
    private val origin get() = server.url("/").toString().dropLast(1)
    private val files get() = WalkFiles(root, origin, { client })
    private val old = bytes(1)
    private val next = bytes(2)

    private fun bytes(n: Int) = ByteArray(98_304) { n.toByte() }.also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).put("TOPONETW".toByteArray()).putInt(128)
    }
    private fun pointer(name: String, data: ByteArray) =
        """{"url":"/topo/$name.tnk","bytes":${data.size},"sha256":"${sha256(data)}"}"""
    private fun respond(name: String, data: ByteArray, body: ByteArray? = data) {
        server.enqueue(MockResponse().setBody(pointer(name, data)))
        server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(data, 0, 65_536)))
        if (body != null) server.enqueue(MockResponse().setBody(Buffer().write(body)))
    }

    @After fun stop() { scope.cancel(); server.shutdown() }

    @Test fun startupOfflineDefersEvenThePointerAndRestoresOnTheFirstMeteredConnection() {
        val online = java.util.concurrent.atomic.AtomicBoolean(false)
        respond("one", old)
        val n = WalkNetwork(root, origin, { client }, scope, connected = online::get)
        n.start()
        runBlocking { withTimeout(5000) { n.coverage.first { !it.checking } } }
        assertFalse(n.coverage.value.failed)
        assertEquals(0, server.requestCount)
        online.set(true)
        n.reconnected()
        runBlocking { withTimeout(5000) { n.coverage.first { it.available && !it.checking } } }
        assertEquals(2, server.requestCount)
        assertFalse(n.coverage.value.ready)
        assertEquals("one.tnk", n.name.value)
    }

    @Test fun anInterruptedOrCorruptUpdatePreservesThePreviousNetworkEvenAfterRestart() {
        respond("one", old)
        val n = WalkNetwork(root, origin, { client }, scope) { true }
        n.start()
        runBlocking { withTimeout(5000) { n.coverage.first { it.ready } } }
        assertEquals("one.tnk", n.name.value)
        assertEquals(setOf("one.tnk", "network.json"), root.list()!!.toSet())
        listOf(next.copyOf(40_000), next.copyOf().also { it[200] = 8 }).forEach { bad ->
            respond("two", next, bad)
            val finished = server.requestCount + 3
            n.refresh()
            runBlocking { withTimeout(5000) {
                n.coverage.first { it.failed && !it.downloading && server.requestCount >= finished }
            } }
            assertTrue(n.coverage.value.ready)
            assertEquals("one.tnk", n.name.value)
            assertArrayEquals(old, files.stored()!!.whole!!.readBytes())
            assertEquals(setOf("one.tnk", "network.json"), root.list()!!.toSet())
        }
        respond("two", next)
        n.keepAll()
        runBlocking { withTimeout(5000) {
            n.name.first { it == "two.tnk" }
            n.coverage.first { it.ready && !it.downloading && !it.failed }
        } }
        assertArrayEquals(next, files.stored()!!.whole!!.readBytes())
        assertEquals(setOf("two.tnk", "network.json"), root.list()!!.toSet())
    }

    @Test fun queuedCountryDownloadLeavesInteractiveRoutingAvailableUntilUnmetered() {
        val allowed = java.util.concurrent.atomic.AtomicBoolean()
        respond("one", old)
        val n = WalkNetwork(root, origin, { client }, scope, wholeHttp = {
            if (!allowed.get()) throw nz.bushline.app.download.WaitingForUnmetered()
            client
        })
        n.start()
        runBlocking { withTimeout(5000) { n.coverage.first { it.available } } }
        n.keepAll()
        runBlocking { withTimeout(5000) { n.coverage.first { it.waiting } } }
        assertEquals(2, server.requestCount)
        assertTrue(n.coverage.value.available)
        assertFalse(n.coverage.value.failed)
        assertNull(files.stored()!!.whole)
        allowed.set(true)
        n.reconnected()
        runBlocking { withTimeout(5000) { n.coverage.first { it.ready } } }
        assertEquals(3, server.requestCount)
        assertArrayEquals(old, files.stored()!!.whole!!.readBytes())
        assertFalse(n.coverage.value.waiting)
    }

    @Test fun aMeteredPhoneCanKeepTheCurrentRevisionWithOneMoreRequest() {
        respond("one", old)
        val n = WalkNetwork(root, origin, { client }, scope)
        n.start()
        runBlocking { withTimeout(5000) { n.coverage.first { it.available && !it.checking } } }
        assertFalse(n.coverage.value.ready)
        assertEquals(old.size.toLong(), n.coverage.value.total)
        assertEquals(2, server.requestCount)
        assertNull(files.stored()!!.whole)
        n.keepAll()
        runBlocking { withTimeout(5000) { n.coverage.first { it.ready } } }
        assertEquals(3, server.requestCount)
        assertEquals("bytes=0-65535", listOf(server.takeRequest(), server.takeRequest()).last().getHeader("Range"))
        assertNull(server.takeRequest().getHeader("Range"))
        assertArrayEquals(old, files.stored()!!.whole!!.readBytes())
        // A bit flip cannot produce a false "ready offline" after restart.
        File(root, "one.tnk").writeBytes(next)
        assertNull(files.stored())
    }

    @Test fun joiningWiFiFetchesTheBodyAndInvalidatesFallbackRoutesForTheSameHeader() {
        respond("one", old)
        val wifi = java.util.concurrent.atomic.AtomicBoolean(false)
        val n = WalkNetwork(root, origin, { client }, scope, unmetered = wifi::get)
        n.start()
        runBlocking { withTimeout(5000) { n.coverage.first { it.available && !it.checking } } }
        val partial = n.revision.value
        wifi.set(true)
        n.reconnected()
        runBlocking { withTimeout(5000) { n.coverage.first { it.ready } } }
        assertEquals(3, server.requestCount)
        assertEquals("one.tnk", n.name.value)
        assertTrue(partial < n.revision.value)
        assertTrue(n.coverage.value.ready)
        assertArrayEquals(old, files.stored()!!.whole!!.readBytes())
    }

    @Test fun unboundedOrMisdirectedTileResponsesAreNotKept() {
        val files = files
        server.enqueue(MockResponse().setChunkedBody("a".repeat(40_000), 2048))
        assertThrows(IOException::class.java) { files.latest(null) }
        respond("one", old, null)
        val pack = files.latest(null)
        val block = NetWire.Block(43, 200, 18)
        server.enqueue(MockResponse().setBody(Buffer().write(old)))
        assertThrows(IOException::class.java) { files.readBlock(pack, block) }
        server.enqueue(MockResponse().setResponseCode(206).setChunkedBody("x".repeat(19), 8))
        assertThrows(IOException::class.java) { files.readBlock(pack, block) }
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-17/2000").setBody("p".repeat(18)))
        assertThrows(IOException::class.java) { files.readBlock(pack, block) }
        assertFalse(files.blockFile(pack, 43).exists())
        server.enqueue(MockResponse().setResponseCode(206).setBody("p".repeat(18)))
        val bytes = files.readBlock(pack, block)
        assertEquals(18, bytes.size)
        assertArrayEquals(bytes, files.readBlock(pack, block))
    }
}
