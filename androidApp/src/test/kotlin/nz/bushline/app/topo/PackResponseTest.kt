package nz.bushline.app.topo

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class PackResponseTest {
    /** Simulate a proxy ignoring Range without allocating a large pack as a fixture. */
    @Test fun headerStopsAtPrefixEvenWhenTheServerOffersTheWholeCountry() {
        var read = 0L
        val stream = object : Source {
            override fun close() = Unit
            override fun timeout() = Timeout.NONE
            override fun read(sink: Buffer, byteCount: Long): Long {
                read += byteCount
                check(read <= 65536 + 8192)
                sink.write(ByteArray(byteCount.toInt()))
                return byteCount
            }
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentLength() = 1_500_000_000L
            override fun contentType() = null
            override fun source(): BufferedSource = stream
        }
        val response = Response.Builder().request(Request.Builder().url("https://example.test/topo").build())
            .code(200).message("OK").protocol(Protocol.HTTP_1_1).body(body).build()
        response.use {
            assertEquals(65536, it.packBytes(0L..65535, false, 1024).size)
            assertThrows(IOException::class.java) { it.packBytes(1L..1024, true, 1024) }
            assertThrows(IOException::class.java) { it.packBytes(null, false, 1024) }
        }
    }
}
