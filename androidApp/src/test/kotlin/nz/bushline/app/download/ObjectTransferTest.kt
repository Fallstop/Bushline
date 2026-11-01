package nz.bushline.app.download

import nz.bushline.shared.download.ObjectRef
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class ObjectTransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val bytes = ByteArray(2 * 1024 * 1024 + 71) { (it % 251).toByte() }
    private val ref get() = hosted(bytes).components.single().objectRef
    private fun transfer(transport: DownloadTransport): ObjectTransfer {
        val staging = File(temp.root, "staging").apply { mkdirs() }
        val objects = File(temp.root, "objects").apply { mkdirs() }
        return ObjectTransfer(staging, objects, transport, DurableFiles()) {}
    }
    private fun pause(): Long {
        val control = DownloadControl()
        assertThrows(DownloadStopped::class.java) {
            transfer(MemoryTransport(bytes)).fetch(ref, control::check) { control.pause() }
        }
        return transfer(MemoryTransport(bytes)).readState(ref.sha256)!!.offset
    }

    @Test fun pauseResumeRecreatedTransferUsesExactRangeAndBoundedProgress() {
        val offset = pause()
        assertEquals(1024 * 1024L, offset)
        val transport = MemoryTransport(bytes)
        val progress = mutableListOf<TransferProgress>()
        val engine = transfer(transport)
        engine.recover()
        assertEquals(DownloadState.PAUSED, engine.readState(ref.sha256)!!.state)
        val file = engine.fetch(ref, {}, progress::add)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals("bytes=$offset-", transport.requests.single()["Range"])
        assertEquals(ref.etag, transport.requests.single()["If-Range"])
        assertTrue(progress.size <= 3)
        assertTrue(progress.all { it.durableBytes <= ref.bytes })
    }

    @Test fun ignoredRangeRestartsRatherThanAppending() {
        pause()
        val file = transfer { _, _ -> response(ref, bytes) }.fetch(ref, {}) {}
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun invalid206HeadersNeverAppend() {
        val offset = pause()
        val variants = listOf(
            mapOf("Content-Range" to "bytes 0-${ref.bytes - 1}/${ref.bytes}"),
            mapOf("Content-Range" to "bytes $offset-${ref.bytes - 1}/${ref.bytes + 1}"),
            mapOf("Content-Length" to "4"),
            mapOf("ETag" to "\"changed\""),
            mapOf("Content-Encoding" to "gzip"),
        )
        for (headers in variants) {
            assertThrows(IllegalArgumentException::class.java) {
                transfer { _, _ -> response(ref, bytes, offset.toInt(), headers = headers) }.fetch(ref, {}) {}
            }
            assertEquals(offset, File(temp.root, "staging/${ref.sha256}.part").length())
        }
    }

    @Test fun badHashResetsPartialAndNeverPublishes() {
        val bad = bytes.copyOf().also { it[0] = 42 }
        assertThrows(IllegalStateException::class.java) {
            transfer { _, _ -> response(ref, bad) }.fetch(ref, {}) {}
        }
        assertFalse(File(temp.root, "objects/${ref.sha256}").exists())
        assertEquals(0L, transfer(MemoryTransport(bytes)).readState(ref.sha256)!!.offset)
    }

    @Test fun prematureEofSavesOnlyActualFlushedBytes() {
        val short = bytes.copyOfRange(0, 12345)
        assertThrows(java.io.EOFException::class.java) {
            transfer { _, _ -> Response(200, mapOf("ETag" to ref.etag, "Content-Length" to ref.bytes.toString()), ByteArrayInputStream(short)) }
                .fetch(ref, {}) {}
        }
        assertEquals(12345L, transfer(MemoryTransport(bytes)).readState(ref.sha256)!!.offset)
        assertArrayEquals(bytes, transfer(MemoryTransport(bytes)).fetch(ref, {}) {}.readBytes())
    }

    @Test fun fullPartial416VerifiesAndPromotes() {
        // Simulate death between completed streaming and object rename.
        var fail = true
        val disk = object : DurableFiles() {
            override fun move(source: File, target: File) {
                if (source.name.endsWith(".part") && fail) { fail = false; throw java.io.IOException("crash") }
                super.move(source, target)
            }
        }
        val first = ObjectTransfer(File(temp.root, "staging").apply { mkdir() },
            File(temp.root, "objects").apply { mkdir() }, MemoryTransport(bytes), disk) {}
        assertThrows(java.io.IOException::class.java) { first.fetch(ref, {}) {} }
        val http = MemoryTransport(bytes)
        assertArrayEquals(bytes, transfer(http).fetch(ref, {}) {}.readBytes())
        assertEquals("bytes=${bytes.size}-", http.requests.single()["Range"])
    }

    @Test fun invalid416RestartsOnceAndCorruptFullPartialIsNotAccepted() {
        pause()
        var requests = 0
        val file = transfer { _, _ ->
            if (requests++ == 0) Response(416, mapOf("Content-Range" to "bytes */${ref.bytes}", "Content-Length" to "0"))
            else response(ref, bytes)
        }.fetch(ref, {}) {}
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(2, requests)
    }

    @Test fun repeated416IsBounded() {
        var requests = 0
        assertThrows(IllegalArgumentException::class.java) {
            transfer { _, _ ->
                requests++
                Response(416, mapOf("Content-Range" to "bytes */${ref.bytes}", "Content-Length" to "0"))
            }.fetch(ref, {}) {}
        }
        assertEquals(2, requests)
    }

    @Test fun identityChangeAndCancelledStateSurviveRecreation() {
        val control = DownloadControl()
        control.cancel()
        assertThrows(DownloadStopped::class.java) { transfer(MemoryTransport(bytes)).fetch(ref, control::check) {} }
        val engine = transfer(MemoryTransport(bytes))
        engine.recover()
        assertEquals(DownloadState.CANCELLED, engine.readState(ref.sha256)!!.state)
        val changed = ObjectRef(ref.url, ref.sha256, ref.bytes + 1)
        assertThrows(IllegalArgumentException::class.java) { engine.fetch(changed, {}) {} }
    }

    @Test fun recoveryTruncatesUnjournalledTail() {
        val offset = pause()
        File(temp.root, "staging/${ref.sha256}.part").appendBytes(byteArrayOf(1, 2, 3))
        val engine = transfer(MemoryTransport(bytes))
        engine.recover()
        assertEquals(offset, File(temp.root, "staging/${ref.sha256}.part").length())
    }
}
