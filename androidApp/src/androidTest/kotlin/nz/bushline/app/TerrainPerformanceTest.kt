package nz.bushline.app

import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.download.sha256
import nz.bushline.app.elevation.DemTileStore
import nz.bushline.app.tileapi.DemFill
import nz.bushline.shared.elevation.*
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Replay tooling/maps/dem_fixture.py in a release-mode process, entirely offline.
 * The raw pixels, fractional samples and per-cell datum come from a separate PIL decoder. */
@RunWith(AndroidJUnit4::class)
class TerrainPerformanceTest {
    private data class Tile(val z: Int, val x: Int, val y: Int, val profileSha: String, val reliefSha: String, val bytes: ByteArray)
    private data class Check(val name: String, val at: LatLon, val status: String, val height: Double?)

    @Test fun nationalCells() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineTerrainPerformance") == "true")
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        fun read(name: String) = assets.open("national-dem/$name").use { it.readBytes() }
        fun rows(name: String) = read("$name.tsv").decodeToString().trim().lines().map { it.split('\t') }
        val edition = read("release").decodeToString()
        val layer = Layer.parse(read("layer.json"), edition, "elevation")
        val index = CellIndex.parse(read("cells.json"), layer)
        val encoding = DemEncoding.of(layer)!!
        val tiles = rows("tiles").map { (z, x, y, h, r) -> Tile(z.toInt(), x.toInt(), y.toInt(), h, r, read("$z-$x-$y.webp")) }
        val checks = rows("checks").map { (name, lat, lon, status, height) ->
            Check(name, LatLon(lat.toDouble(), lon.toDouble()), status, height.toDoubleOrNull())
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val tile = tiles.single { path.endsWith("/${it.z}/${it.x}/${it.y}") }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(tile.bytes.toResponseBody()).build()
        }.build()
        val store = DemTileStore(client, "https://test.invalid", index, encoding)
        val buffer = ByteBuffer.allocate(layer.tileSize * layer.tileSize * 4).order(ByteOrder.LITTLE_ENDIAN)
        val sea = DemFill.seaLevel(encoding)
        for (t in tiles) {
            val pixels = (store.fetch(t.z, t.x, t.y) as DemFetch.Found).tile
            buffer.rewind()
            for (y in 0 until pixels.size) for (x in 0 until pixels.size) buffer.putFloat(pixels.at(x,y))
            assertEquals("Profile ${t.x}/${t.y}", t.profileSha, sha256(buffer.array()))
            val raw = DemFill.png(t.bytes, sea) ?: t.bytes
            val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
            val argb = IntArray(pixels.size * pixels.size)
            bitmap.getPixels(argb, 0, pixels.size, 0, 0, pixels.size, pixels.size)
            bitmap.recycle()
            buffer.asIntBufferAtStart().put(argb)
            assertEquals("Relief ${t.x}/${t.y}", t.reliefSha, sha256(buffer.array()))
        }
        val sampler = DemSampler(index, store)
        for (c in checks) {
            val got = sampler.sample(c.at.lat, c.at.lon)
            when (got) {
                is DemPoint.Height -> {
                    assertEquals(c.name, c.status, got.datum.name)
                    assertEquals(c.name, c.height!!, got.metres, 0.0001)
                    assertEquals(layer.maxZoom, got.zoom)
                }
                is DemPoint.Missing -> assertEquals(c.name, c.status, got.why.name)
            }
        }
        val parts = checks.groupBy { it.name }.values.map { listOf(it.first().at, it.last().at) }
        val alignment = DemAlignment(SourceKind.MAP_SELECTION, edition, layer.index.blob.sha256)
        fun profile() = (DemProfiles.build(parts, DemSampler(index, store), alignment, PolicyDate(2026,12,1)) as DemProfileResult.Ready).profile
        val ref = profile()
        assertTrue(ref.gaps.isNotEmpty() && ref.verifiedMetres > 0 && ref.verifiedMetres < ref.coveredMetres)
        assertFalse(ref.degraded)
        Log.i(TAG,"release=$edition pixels=${tiles.size * layer.tileSize * layer.tileSize} checked=${checks.size} " +
            "profile=${ref.size} covered=${ref.coveredMetres} verified=${ref.verifiedMetres} gaps=${ref.gaps.size}")
        measure("decode", tiles.size) {
            store.clear()
            for (t in tiles) check(store.fetch(t.z, t.x, t.y) is DemFetch.Found)
            tiles.size.toDouble()
        }
        measure("sample", checks.size * 10) {
            var sum = 0.0
            repeat(10) {
                val dem = DemSampler(index, store)
                for (c in checks) sum += (dem.sample(c.at.lat, c.at.lon) as? DemPoint.Height)?.metres ?: 0.0
            }
            sum
        }
        measure("profile", ref.size) {
            val p = profile()
            p.verifiedMetres + p.ascentMetres + p.descentMetres
        }
    }

    private fun ByteBuffer.asIntBufferAtStart() = apply { rewind() }.asIntBuffer()

    private fun measure(stage: String, count: Int, run: () -> Double) {
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
        val expected = run()
        repeat(9) { round ->
            val bytes = allocated()
            val start = System.nanoTime()
            val result = run()
            val elapsed = System.nanoTime() - start
            val delta = allocated() - bytes
            assertEquals(expected, result, 1e-8)
            Log.i(TAG, "stage=$stage round=$round count=$count us=${elapsed / 1000} allocated=$delta sum=$result")
        }
    }

    companion object { private const val TAG = "BushlineDEM" }
}
