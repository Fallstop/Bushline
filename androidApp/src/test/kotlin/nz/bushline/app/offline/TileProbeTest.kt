package nz.bushline.app.offline

import kotlinx.coroutines.runBlocking
import nz.bushline.app.download.*
import nz.bushline.app.tileapi.*
import nz.bushline.shared.offline.AreaPieces
import nz.bushline.shared.tileapi.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TileProbeTest {
    private val layers = listOf("osm" to "mvt", "elevation" to "webp")
    private val ring = AreaPlanner.bounds(Bounds(-25.0, 3.0, -24.8, 3.3))
    private val draft = AreaDraft(ring, setOf("osm", "elevation"))
    private val sample = "terrain at several addresses".toByteArray()

    @Test fun acceptedSizeSurvivesQueueRestartInstallReopenAndOverlap() = runBlocking {
        FakeRelease(layers).use { fake ->
            val origin = fake.server.url("/").toString().replace("localhost", "127.0.0.1").trimEnd('/')
            val transport = OriginHttpTransport(origin, true)
            val root = Files.createTempDirectory("terrain-receipt").toFile()
            val metadata = MetadataClient(transport, root)
            val release = metadata.refresh()
            val probe = TileProbe(origin)
            val index = release.indices.first { it.layer.id == "elevation" }
            val window = TileWindow.find(index, ring)!!
            val empty = Tile(1, 1, 0)
            assertTrue(empty in window.tiles)
            for (t in window.tiles) fake.paths[TileLayer.TERRAIN.path("r1", t)] = if (t == empty) byteArrayOf() else sample
            val request = Quoting(draft, release, emptySet(), emptySet(), null)
            val quote = request.measure(null, { _, _ -> null }, probe)!!
            val heights = checkNotNull(quote.tiles.singleOrNull())
            assertEquals(window.tiles, heights.parts.keys)
            assertTrue(heights.matches(index))
            assertEquals(sample.size.toLong(), quote.quote!!.layer("elevation")!!.bytes)
            assertEquals(window.tiles.size, fake.requestedPaths().count { "/t/elevation/" in it })
            assertEquals(heights, probe.measure(window))
            assertEquals(window.tiles.size, fake.requestedPaths().count { "/t/elevation/" in it })
            val piece = AreaPieces.tiles(heights, ring).single()
            assertEquals(sample.size.toLong(), piece.bytes)
            assertTrue(piece.shapes.isNotEmpty())
            val rec = AreaRecord("one", "River", ring, quote.selected, 0, true, pendingTiles = listOf(heights))
            val records = AreaRecords(File(root, "records"))
            records.save(rec)
            val saved = records.load().getValue(rec.id)
            assertEquals(rec, saved)
            val exact = saved.tilesFor(release.indices, emptyList())
            assertEquals(listOf(heights), exact)
            val plan = saved.plan(release.indices, emptySet(), emptySet(), exact)
            assertEquals(quote.downloadBytes, plan.downloadBytes)
            val dir = File(root, "areas")
            DownloadStore(dir, transport, safetyReserveBytes = 0).use { store ->
                AreaStore(store, metadata).use { areas ->
                    assertThrows(IllegalArgumentException::class.java) {
                        areas.install("bad", "r1", plan, release, tiles = listOf(heights.copy(release = "r2")))
                    }
                    areas.install("one", "r1", plan, release, tiles = exact)
                    assertEquals(heights, store.installedManifest("one")?.tiles?.single())
                    val overlap = request.copy(installed = areas.installedHashes()).measure(null, { _, _ -> null }, probe)!!
                    assertEquals(0L, overlap.downloadBytes)
                    areas.install("two", "r1", plan, release, tiles = exact)
                    areas.delete("one")
                    assertEquals(window.tiles.size + 1, fake.requestedPaths().count { "/t/elevation/" in it })
                }
            }
            DownloadStore(dir, transport, safetyReserveBytes = 0).use { store ->
                AreaStore(store, metadata).use { areas ->
                    assertArrayEquals(sample, areas.resolve("r1", "elevation", Tile(0, 0, 0))!!.bytes)
                    assertArrayEquals(sample, areas.resolve("r2", "elevation", Tile(1, 0, 0))!!.bytes)
                    assertNull(areas.resolve("r1", "elevation", empty)!!.bytes)
                    assertNull(areas.resolve("r2", "elevation", empty))
                }
            }
        }
    }

    @Test fun mixedLayersKeepGzipAndShareIdenticalTilesWhenReopened() = runBlocking {
        FakeRelease(layers + listOf("satellite" to "avif", "aerial" to "avif")).use { fake ->
            val origin = fake.server.url("/").toString().replace("localhost", "127.0.0.1").trimEnd('/')
            val transport = OriginHttpTransport(origin, true)
            val root = Files.createTempDirectory("mixed-tiles").toFile()
            val metadata = MetadataClient(transport, root)
            val release = metadata.refresh()
            val probe = TileProbe(origin)
            val imagery = "same image in two layers".toByteArray()
            val data = mapOf("elevation" to sample, "osm" to fake.gzipMvt, "aerial" to imagery, "satellite" to imagery)
            for (index in release.indices) {
                val window = TileWindow.find(index, ring)!!
                for (t in window.tiles) fake.paths[window.layer.path("r1", t)] = data.getValue(index.layer.id)
            }
            val request = Quoting(AreaDraft(ring, data.keys), release, emptySet(), emptySet(), null)
            val quote = request.measure(null, { _, _ -> null }, probe)!!
            assertFalse(quote.copy(measuring = true).matches(request.draft))
            assertEquals(data.keys, quote.tiles.map { it.layer.id }.toSet())
            val plan = quote.quote!!.plan!!
            assertEquals(3, plan.objects.size)
            assertEquals((sample.size + fake.gzipMvt.size + imagery.size).toLong(), quote.downloadBytes)
            val record = AreaRecord("one", "Test", ring, data.keys, 0, true, pendingTiles = quote.tiles)
            assertEquals(record, AreaRecords.parse(AreaRecords.encode(record)))
            val dir = File(root, "areas")
            DownloadStore(dir, transport, safetyReserveBytes = 0).use { store ->
                AreaStore(store, metadata).use { areas ->
                    assertThrows(DownloadStopped::class.java) {
                        areas.install("one", "r1", plan, release, tiles = quote.tiles, check = { throw DownloadStopped(DownloadState.PAUSED) })
                    }
                    assertEquals(quote.tiles, store.jobs().single().manifest.tiles)
                }
            }
            DownloadStore(dir, transport, safetyReserveBytes = 0).use { store ->
                val paused = store.jobs().single().manifest
                assertEquals(quote.downloadBytes, paused.totalUniqueBytes)
                store.installBlocking(paused)
                AreaStore(store, metadata).use { areas ->
                    val snap = StoreSnap.read(areas, { _, _ -> release })
                    val restored = AreaUiBuilder.orphans(snap, emptySet()).single()
                    assertEquals(record.layers, restored.layers)
                    for (set in quote.tiles) {
                        for (t in set.parts.keys) {
                            val value = areas.resolve("r1", set.layer.id, t)!!
                            assertArrayEquals(data.getValue(set.layer.id), value.bytes)
                            assertEquals(set.layer.compression, value.compression)
                        }
                    }
                    val saved = store.installedManifest("one")!!
                    assertEquals(1, saved.components.count { it.format == "avif" })
                    assertEquals(TileLayer.STREETS, saved.components.single { it.format == "mvt" }.objectRef.tileLayer)
                }
            }
        }
    }

    @Test fun badValidatorsLeaveAnArchiveQuoteAndDeselectionMakesNoRequests() = runBlocking {
        FakeRelease(layers).use { fake ->
            val origin = fake.server.url("/").toString().replace("localhost", "127.0.0.1").trimEnd('/')
            val release = MetadataClient(OriginHttpTransport(origin, true), Files.createTempDirectory("terrain").toFile()).refresh()
            val probe = TileProbe(origin)
            val index = release.indices.first { it.layer.id == "elevation" }
            val window = TileWindow.find(index, ring)!!
            for (t in window.tiles) fake.paths[TileLayer.TERRAIN.path("r1", t)] = sample
            val request = Quoting(draft, release, emptySet(), emptySet(), null)
            request.copy(draft = draft.copy(layers = setOf("osm"))).measure(null, { _, _ -> null }, probe)
            assertFalse(fake.requestedPaths().any { "/t/elevation/" in it })
            fake.corruptPath = TileLayer.TERRAIN.path("r1", Tile(0, 0, 0))
            val fallback = request.measure(null, { _, _ -> null }, probe)
            assertEquals(request.compute(null), fallback)
            assertTrue(fake.requestedPaths().any { it == fake.corruptPath })
        }
    }
}
