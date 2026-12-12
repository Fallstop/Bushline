package nz.bushline.app.download

import nz.bushline.shared.download.AreaRelease
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.tileapi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentLinkedQueue

class TilePagesTest {
    @get:Rule val temp = TemporaryFolder()
    private val payload = ByteArray(32768) { (it * 31 xor (it shr 7)).toByte() }
    private val archive = Blob(sha256(payload),payload.size.toLong())
    private val blocks = (0..4).map { i -> payload.copyOfRange(127 + i * 301, 127 + (i+1)*301) }
    private val digests = blocks.map { sha256(it) }
    private val snapshot = "{}".toByteArray()
    private val requests = ConcurrentLinkedQueue<String>()
    private val etag = "\"sha256-${archive.sha256}\""
    private var bad = ""
    private val objects get() = File(temp.root,"objects")
    private fun store(disk: DurableFiles = DurableFiles()) = DownloadStore(temp.root, DownloadTransport { url, headers ->
        assertEquals(archive.url,url)
        assertEquals("identity",headers.getValue("Accept-Encoding"))
        assertEquals(etag,headers.getValue("If-Match"))
        val range = headers.getValue("Range").removePrefix("bytes=")
        requests += range
        val start = range.substringBefore('-').toInt()
        val end = range.substringAfter('-').toInt()
        val bytes = payload.copyOfRange(start,end+1)
        val response = mutableMapOf("ETag" to etag, "Content-Length" to bytes.size.toString(),
            "Content-Range" to "bytes $range/${archive.bytes}")
        when (bad) {
            "content" -> bytes[bytes.lastIndex]++
            "tag" -> response["ETag"] = "other"
            "offset" -> response["Content-Range"] = "bytes 0-$end/${archive.bytes}"
            "length" -> response["Content-Length"] = "0"
            "encoding" -> response["Content-Encoding"] = "gzip"
        }
        Response(if (bad == "full") 200 else 206,response,ByteArrayInputStream(when (bad) {
            "short" -> bytes.copyOf(bytes.size-1)
            "tail" -> bytes + 0
            else -> bytes
        }))
    }, safetyReserveBytes = 0,disk = disk)

    private fun manifest(id: String, vararg members: Int): HostedManifest {
        val parts = members.associate { i -> Tile(17,4,i) to Blob(digests[i],301) }
        val slices = parts.keys.associateWith { TileSlice(archive,127 + it.y*301L) }
        val group = TileReceipt(TileLayer.AERIAL,"nz",setOf(archive.sha256),parts,slices)
        return HostedManifest.area(id,"r1",group.blobs,release=AreaRelease(sha256(snapshot),snapshot),tiles=listOf(group))
    }

    private fun StoredPack.read(i: Int) = tiles[digests[i]]?.read() ?: files.getValue(digests[i]).readBytes()

    @Test fun contiguousOutOfOrderRequestsCommitTogetherAndOverlapCompactsUnderAnOpenLease() {
        val all = manifest("all",4,0,3,1,2)
        val right = manifest("right",3,4)
        store().use { s ->
            val a = s.installBlocking(all)
            assertTrue(a.dataStored)
            assertEquals(5,a.tiles.size)
            assertEquals(listOf("127-1631"),requests.toList())
            assertEquals(1,objects.list()!!.size)
            s.installBlocking(right)
            assertEquals(1,requests.size)
        }
        store().use { s ->
            val left = s.acquire("all")!!
            val b = s.acquire("right")!!
            val before = s.usage()
            s.deletePack("all")
            for (i in 0..4) assertArrayEquals(blocks[i],left.pack.read(i))
            assertEquals(before.uniqueObjectBytes,s.usage().uniqueObjectBytes)
            left.close()
            s.collectGarbage()
            assertTrue(s.usage().uniqueObjectBytes < before.uniqueObjectBytes)
            assertEquals(1,objects.list()!!.size)
            for (i in 3..4) assertArrayEquals(blocks[i],b.pack.read(i))
            b.close()
        }
        store().use { s ->
            s.acquire("right")!!.use { b -> assertArrayEquals(blocks[4],b.pack.read(4)) }
            s.deletePack("right")
            assertTrue(objects.list()!!.isEmpty())
        }
    }

    @Test fun corruptMemberRepairsItsOwnBytesWithoutDroppingOrRefetchingSiblings() {
        val all = manifest("all",0,1,2,3,4)
        store().use { it.installBlocking(all) }
        val file = objects.listFiles()!!.single()
        val stamp = file.lastModified()
        RandomAccessFile(file,"rw").use { f ->
            val position = file.length() - 3*301
            f.seek(position)
            val flipped = f.read() xor 1
            f.seek(position)
            f.write(flipped)
        }
        assertTrue(file.setLastModified(stamp))
        requests.clear()
        store().use { s ->
            var checked = 0L
            s.verifyArea("all",progress = { checked += it })
            assertEquals(1505L,checked)
            assertEquals(setOf(digests[2]),s.missingObjects())
            s.acquireMap("all")!!.use { lease ->
                assertFalse(lease.pack.dataStored)
                assertArrayEquals(blocks[4],lease.pack.read(4))
                assertTrue(s.installBlocking(all).dataStored)
                assertEquals(listOf("729-1029"),requests.toList())
                s.collectGarbage()
                assertArrayEquals(blocks[3],lease.pack.read(3))
            }
        }
        store().use { s ->
            s.verifyArea("all")
            assertTrue(s.missingObjects().isEmpty())
            s.acquire("all")!!.use { a -> for (i in 0..4) assertArrayEquals(blocks[i],a.pack.read(i)) }
        }
    }

    @Test fun aManualCheckDetectsDamageToTheTableEvenWithAllTheBodiesStillReadable() {
        val all = manifest("all",0,1,2,3,4)
        store().use { s ->
            s.installBlocking(all)
            val file = objects.listFiles()!!.single()
            val time = file.lastModified()
            RandomAccessFile(file,"rw").use { it.writeInt(0) }
            assertTrue(file.setLastModified(time))
            var checked = 0L
            s.verifyArea("all",progress = { checked += it })
            assertEquals(1505L,checked)
            assertEquals(digests.toSet(),s.missingObjects())
            s.acquireMap("all")!!.use { assertFalse(it.pack.dataStored) }
            assertTrue(s.installBlocking(all).dataStored)
            s.verifyArea("all")
            assertTrue(s.missingObjects().isEmpty())
        }
        store().use { s ->
            s.acquire("all")!!.use { a -> for (i in 0..4) assertArrayEquals(blocks[i],a.pack.read(i)) }
        }
    }

    @Test fun aBadDirectoryCannotSizeReadsOrPresentMissingTilesAsReady() {
        val all = manifest("all",0,1,2,3,4)
        store().use { it.installBlocking(all) }
        RandomAccessFile(objects.listFiles()!!.single(),"rw").use { f -> f.seek(4); f.writeInt(Int.MAX_VALUE) }
        store().use { s ->
            assertEquals(digests.toSet(),s.missingObjects())
            assertTrue(s.installBlocking(all).dataStored)
        }
    }

    @Test fun aPauseBetweenGroupsKeepsOnlyWholeVerifiedPagesAndResumesTheGap() {
        val all = manifest("all",0,1,3,4)
        var stop = false
        store().use { s ->
            assertThrows(DownloadStopped::class.java) {
                s.installBlocking(all,check = { if (stop) throw DownloadStopped(DownloadState.PAUSED) }) { stop=true }
            }
            assertEquals(602L,s.durableBytes(all).values.sum())
        }
        requests.clear()
        store().use { s ->
            assertTrue(s.installBlocking(s.jobs().single().manifest).dataStored)
            assertEquals(listOf("1030-1631"),requests.toList())
        }
    }

    @Test fun noTileFromAnUntrustedBatchCommits() {
        val group = manifest("all",0,1,2,3)
        store().use { s ->
            for (case in listOf("content","tag","offset","length","encoding","full","short","tail")) {
                bad = case
                val failure = runCatching { s.installBlocking(group) }.exceptionOrNull()
                assertTrue(case, failure is IllegalArgumentException || failure is IOException)
                assertTrue(objects.list()!!.isEmpty())
            }
        }
    }
}
