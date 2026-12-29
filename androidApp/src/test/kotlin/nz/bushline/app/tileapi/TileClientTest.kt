package nz.bushline.app.tileapi

import nz.bushline.app.download.*
import nz.bushline.shared.tileapi.*
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TileClientTest {
    private fun dir() = Files.createTempDirectory("tile-client").toFile()
    private fun client(fake: FakeRelease, root: File) = MetadataClient(OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true), root)
    @Test fun verifiedMetadataPersistsAndRejectsTampering() = FakeRelease().use { fake ->
        val root = dir(); val c = client(fake, root)
        val release = c.refresh()
        assertEquals(3, release.indices.size)
        assertEquals("r1", client(fake, root).lastVerified()!!.release.id)
        // The same pointer is the release already verified here, so only the pointer is fetched.
        val before = fake.requestedPaths().size
        assertSame(release, c.refresh())
        assertEquals(listOf("/v1/release"), fake.requestedPaths().drop(before))
        fake.corruptPath = "/v1/r/r1/layers/aerial.json"
        // A phone without the release fetches all of it and refuses the tampered layer; this one never asks for it.
        assertThrows(IllegalArgumentException::class.java) { client(fake, dir()).refresh() }
        assertSame(release, c.refresh())
        // A changed pointer is fetched in full here too, and a refresh that fails leaves the stored release as it was.
        val pointer = fake.paths.getValue("/v1/release")
        fake.paths["/v1/release"] = pointer.decodeToString().replace("\"retained\":[]", "\"retained\": []").also { assertNotEquals(pointer.decodeToString(), it) }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) { c.refresh() }
        assertEquals("r1", c.lastVerified()!!.release.id)
        assertEquals("r1", client(fake, root).lastVerified()!!.release.id)
        fake.paths["/v1/release"] = pointer
        val layer = release.indices.first().layer
        assertThrows(IllegalArgumentException::class.java) { verify(byteArrayOf(), layer.index.blob) }
        assertThrows(IllegalArgumentException::class.java) { CellIndex.parse(ByteArray(INDEX_LIMIT + 1), layer) }
        assertThrows(IllegalArgumentException::class.java) { Layer.parse(ByteArray(JSON_LIMIT + 1), "r1", "aerial") }
        val index = fake.paths.getValue(layer.index.url).decodeToString()
        assertThrows(IllegalArgumentException::class.java) { CellIndex.parse(index.replace("\"x\":0", "\"x\":2").toByteArray(), layer) }
        Unit
    }
    @Test fun gzippedMetadataIsVerifiedDecodedAndPlainAnswersStillRead() = FakeRelease().use { fake ->
        val plain = client(fake, dir()).refresh()
        assertEquals(0, fake.gzipped.get())
        fake.gzipJson = true
        val packed = client(fake, dir()).refresh()
        // The pointer, then a descriptor and a cell index for each of the three layers.
        assertEquals(7, fake.gzipped.get())
        assertArrayEquals(plain.snapshot, packed.snapshot)
        assertEquals(3, packed.indices.size)
        // The hash is of the JSON, so a gzip of the wrong bytes is refused like the wrong bytes.
        fake.corruptPath = "/v1/r/r1/layers/aerial.json"
        assertThrows(IllegalArgumentException::class.java) { client(fake, dir()).refresh() }
        // A whole answer that is not a whole gzip is a bad body too, not a failing network.
        fake.corruptPath = null
        fake.brokenGzip = true
        assertThrows(IllegalArgumentException::class.java) { client(fake, dir()).refresh() }
        Unit
    }
    @Test fun polygonPlanDedupeDiffAndAreaDurability() = FakeRelease().use { fake ->
        val root = dir(); val metadata = client(fake, File(root, "metadata")); val r = metadata.refresh()
        val polygon = AreaPlanner.bounds(Bounds(-170.0, 5.0, -10.0, 70.0))
        val all = AreaPlanner.plan(r.indices, polygon, 0..1)
        assertEquals(6, all.objects.size)
        assertEquals(all.totalBytes, all.downloadBytes)
        val dedupe = AreaPlanner.plan(r.indices, polygon, 0..1, all.objects.map { it.sha256 }.toSet(), setOf("old"))
        assertEquals(0, dedupe.downloadBytes); assertEquals(setOf("old"), dedupe.removedHashes)
        val transport = OriginHttpTransport(fake.server.url("/").toString().replace("localhost", "127.0.0.1"), true)
        val storeDir = File(root, "areas")
        var store = DownloadStore(storeDir, transport, safetyReserveBytes = 0)
        var areas = AreaStore(store, metadata)
        areas.install("test", "r1", all, r)
        assertArrayEquals(fake.gzipMvt, areas.resolve("r1", "osm", Tile(1, 0, 0))!!.bytes)
        // Installs hold the store monitor for whole transfers; tile resolution must not wait on it.
        var resolved: InstalledTile? = null
        synchronized(store) { Thread { resolved = areas.resolve("r1", "osm", Tile(1, 0, 0)) }.apply { start(); join(5_000) } }
        assertArrayEquals(fake.gzipMvt, resolved!!.bytes)
        val lease = areas.acquire("test")!!
        val file = lease.pack.files.values.first()
        areas.delete("test"); assertTrue(file.exists()); lease.close(); store.collectGarbage(); assertFalse(file.exists())
        areas.install("test", "r1", all, r)
        assertThrows(IllegalStateException::class.java) { areas.install("test", "r2", all, r, { error("interrupted") }) }
        assertEquals("r1", store.installedManifest("test")!!.revision)
        areas.close(); store.close()
        store = DownloadStore(storeDir, transport, safetyReserveBytes = 0)
        areas = AreaStore(store, metadata)
        assertEquals("r1", store.installedManifest("test")!!.revision)
        assertNotNull(areas.resolve("r1", "aerial", Tile(1, 0, 0)))
        // Deleting reclaims objects once the resolver snapshot lets go, without a manual collection.
        val installedFiles = areas.acquire("test")!!.use { it.pack.files.values.toList() }
        areas.delete("test")
        assertTrue(installedFiles.none { it.exists() })
        areas.close(); store.close()
    }
    @Test fun installedWinsOfflineAndGzipIsDecodedOnBothPaths() = FakeRelease().use { fake ->
        val origin = fake.server.url("/").toString().removeSuffix("/")
        var online = false
        var local: InstalledTile? = InstalledTile(fake.gzipMvt, "mvt", "gzip")
        val cache = dir()
        val http = tileHttpClient(cache, origin, InstalledTiles { _, _, _ -> local }, { online })
        val request = Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0").build()
        http.newCall(request).execute().use { assertArrayEquals(fake.rawMvt, it.body!!.bytes()) }
        assertEquals(0, fake.server.requestCount)
        local = InstalledTile(null, "mvt", "gzip")
        http.newCall(request).execute().use { assertEquals(204, it.code) }
        local = null
        http.newCall(request).execute().use { assertSaysMissing(it) }
        assertEquals(0, fake.server.requestCount)
        online = true
        http.newCall(request).execute().use { assertArrayEquals(fake.rawMvt, it.body!!.bytes()); assertNull(it.header("Content-Encoding")) }
        assertEquals(1, fake.server.requestCount)
        http.newCall(request).execute().use { assertArrayEquals(fake.rawMvt, it.body!!.bytes()) }
        assertEquals(1, fake.server.requestCount)
        assertTrue(cache.listFiles()!!.isNotEmpty())
        http.cache!!.close()
    }
    @Test fun aReloadFragmentNeverReachesOkHttpSoTheCacheStillAnswers() = FakeRelease().use { fake ->
        val origin = fake.server.url("/").toString().removeSuffix("/")
        val http = tileHttpClient(dir(), origin, InstalledTiles { _, _, _ -> null }, { true })
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0").build()).execute().use { assertEquals(200, it.code) }
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0#1").build()).execute().use { assertArrayEquals(fake.rawMvt, it.body!!.bytes()) }
        assertEquals(1, fake.server.requestCount)
        http.cache!!.close()
    }

    @Test fun offlineTilesSeenOnlineComeFromTheCacheWhateverTheReloadGeneration() = FakeRelease().use { fake ->
        val origin = fake.server.url("/").toString().removeSuffix("/")
        var online = true
        var missed = 0
        val http = tileHttpClient(dir(), origin, InstalledTiles { _, _, _ -> null }, { online }, networkUp = { online }, missed = { missed++ })
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0").build()).execute().close()
        online = false
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0#3").build()).execute().use { assertArrayEquals(fake.rawMvt, it.body!!.bytes()) }
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/topo50/1/0/1#3").build()).execute().use { assertEquals(TileInterceptor.OFFLINE_MISS, it.code) }
        assertEquals(1, fake.server.requestCount)
        assertEquals("only the uncached tile is a miss", 1, missed)
        http.cache!!.close()
    }

    @Test fun liveRasterTilesAreStoredOnceAndAnsweredFromTheCache() = FakeRelease(listOf("aerial" to "avif")).use { fake ->
        val origin = fake.server.url("/").toString().removeSuffix("/")
        val cache = dir()
        val http = tileHttpClient(cache, origin, InstalledTiles { _, _, _ -> null }, { true })
        val path = "/v1/r/r1/t/aerial/0/0/0"
        fake.paths[path] = fake.paths.values.first { it.size > 100 }
        repeat(3) { http.newCall(Request.Builder().url("$origin$path#$it").build()).execute().use { r -> assertEquals(200, r.code); r.body!!.bytes() } }
        assertEquals("the same tile under three reload generations went to the server once", 1, fake.server.requestCount)
        assertEquals(1, http.cache!!.writeSuccessCount())
        http.cache!!.close()
    }

    @Test fun aBodyCutOffMidwayIsAnEmptyTileToo() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(ByteArray(64 * 1024)))
            .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.start()
        val origin = server.url("/").toString().removeSuffix("/")
        val missed = mutableListOf<Boolean>()
        val http = tileHttpClient(dir(), origin, InstalledTiles { _, _, _ -> null }, { true }, missed = { missed += it })
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/aerial/1/0/0").build()).execute().use { assertEquals(TileInterceptor.OFFLINE_MISS, it.code) }
        assertEquals(listOf(false), missed)
        http.cache!!.close(); server.shutdown()
    }

    @Test fun aServerThatDoesNotAnswerGivesAMissingTileAndWaitsForTheNetworksReturn() {
        val down = okhttp3.mockwebserver.MockWebServer().apply { start() }
        val origin = down.url("/").toString().removeSuffix("/")
        down.shutdown()
        val missed = mutableListOf<Boolean>()
        val http = tileHttpClient(dir(), origin, InstalledTiles { _, _, _ -> null }, { true }, missed = { missed += it })
        http.newCall(Request.Builder().url("$origin/v1/r/r1/t/osm/1/0/0").build()).execute().use { assertSaysMissing(it) }
        // Reported as a failure with the network up: it waits for the network's next return, never reloads at once.
        assertEquals(listOf(false), missed)
        http.cache!!.close()
    }

    /** A tile the style can lay paper under. Without it a missing one is as blue as the sea. */
    private fun assertSaysMissing(r: okhttp3.Response) {
        assertEquals(200, r.code)
        assertEquals("no-store, must-revalidate", r.header("Cache-Control"))
        assertTrue(TileInterceptor.MISSING in r.body!!.string())
    }

    @Test fun offlineMissesAreEmptyUncacheableAndReported() {
        var missed = 0
        var up = false
        val tiles = TileInterceptor("https://bushline.invalid", { _, _, _ -> null }, online = { false }, networkUp = { up }, missed = { missed++ })
        val http = okhttp3.OkHttpClient.Builder().addInterceptor(tiles).build()
        http.newCall(Request.Builder().url("https://bushline.invalid/v1/r/r1/t/aerial/3/7/4").build()).execute().use {
            assertEquals(TileInterceptor.OFFLINE_MISS, it.code)
            assertEquals("no-store", it.header("Cache-Control"))
            assertEquals(0, it.body!!.bytes().size)
        }
        assertEquals(1, missed)
        // No origin configured: missing with the network up is not something a reload fixes.
        up = true
        http.newCall(Request.Builder().url("https://bushline.invalid/v1/r/r1/t/osm/3/7/5").build()).execute().close()
        assertEquals(1, missed)
    }

    @Test fun userLayersNeedOnlyTheNetworkNotABushlineOrigin() {
        var up = true
        val tiles = TileInterceptor("https://bushline.invalid", { _, _, _ -> null }, online = { false },
            userHosts = { setOf("tiles.example.nz") }, networkUp = { up })
        val http = okhttp3.OkHttpClient.Builder().addInterceptor(tiles).addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("stub")
                .body("png".toByteArray().toResponseBody()).build()
        }.build()
        val request = Request.Builder().url("https://tiles.example.nz/3/7/4.png").build()
        http.newCall(request).execute().use { assertEquals(200, it.code) }
        up = false
        http.newCall(request).execute().use { assertEquals(TileInterceptor.OFFLINE_MISS, it.code) }
    }
    @Test fun visibleTileRequestsCanFillMoreThanFiveSlotsWithoutUnboundedConcurrency() {
        val entered = java.util.concurrent.CountDownLatch(12)
        val release = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(13)
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val http = tileHttpClient(dir(), "https://bushline.invalid", InstalledTiles { _, _, _ -> null }, { true })
            .newBuilder().addInterceptor { chain ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                entered.countDown()
                try {
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200).message("tile").body(byteArrayOf(1).toResponseBody()).build()
                } finally { active.decrementAndGet() }
            }.build()
        try {
            repeat(13) { x ->
                http.newCall(Request.Builder().url("https://bushline.invalid/v1/r/r1/t/aerial/4/$x/0").build())
                    .enqueue(object : okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) { finished.countDown() }
                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close(); finished.countDown() }
                    })
            }
            assertTrue("twelve requests should run without waiting for the first five", entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(12, peak.get())
        } finally {
            release.countDown()
            assertTrue(finished.await(10, java.util.concurrent.TimeUnit.SECONDS))
            http.dispatcher.executorService.shutdown()
            http.cache!!.close()
        }
    }

    @Test fun origins() {
        assertEquals("http://127.0.0.1:8088", ApiOrigin.validate("http://127.0.0.1:8088", true))
        listOf("http://127.0.0.1:8089", "http://localhost:8088", "https://example.org/", "https://user@example.org", "https://example.org?q=1").forEach {
            assertThrows(IllegalArgumentException::class.java) { ApiOrigin.validate(it, true) }
        }
        assertThrows(IllegalArgumentException::class.java) { ApiOrigin.validate("http://127.0.0.1:8088", false) }
    }
}
