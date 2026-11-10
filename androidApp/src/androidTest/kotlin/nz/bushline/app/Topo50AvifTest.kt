package nz.bushline.app

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import nz.bushline.app.Topo50Tiles.TestTile
import nz.bushline.app.download.DownloadStore
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.tileapi.*
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Topo50 as published (`topo50-2`): AVIF q75 4:2:0, encoded by the pipeline's own `topo50.encode`.
 * [platformDecodeIsFaithfulNearestChroma420] is the publishing gate. Android's platform decoders must give a
 * faithful 4:2:0 decode, and stay within the reference bound the codec study measured.
 * [mapLibreDrawsTileApiTopo50Layer] checks that MapLibre, via the tile API path and the app's `topo50` → `topo`
 * source wiring, draws the selected decoder: platform output normally, independent full desktop bilinear
 * reference pixels when the bundled native decoder is enabled. Platform codec tests remain unchanged.
 *
 * On the Android 16 emulator (2026-11-03) the platform output is bit-identical to libavif with nearest-neighbour
 * chroma upsampling, while the desktop decode (libavif's default, via libyuv) is bilinear. The dav1d planes are the
 * same, and against the lossless reference both are equally close (RMSE 17.70/11.96 vs 18.21/11.48).
 */
@RunWith(AndroidJUnit4::class)
class Topo50AvifTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        const val TAG = "BushlineTopo50"
        // Both sides run dav1d, so the decoded planes are bit-exact. Android 16 upsamples 4:2:0 chroma
        // nearest-neighbour; Pillow/avifdec default to bilinear (they differ by RMSE 7.55-9.02 on these tiles). The
        // gate therefore requires a faithful nearest-chroma 4:2:0 decode (measured bit-identical to
        // `avifdec -u nearest`); the reference bound below shows that is as close to the original as the desktop
        // decode the codec study judged. Accepted 2026-11-03.
        const val MAX_NEAREST_RMSE = 0.5
        const val MAX_NEAREST_PROBE = 1
        // Sanity bound against the lossless reference: desktop decodes give 18.21 and 11.48, nearest chroma 17.70
        // and 11.96, the codec study's worst 4:2:0 sheet mean 18.17. A wrong file or colour space fails here.
        const val MAX_REFERENCE_RMSE = 20.0
        // MapLibre at z17 (16 dp per texel, 3×3 px mean) and z13 (24×24 texel block means): measured within 5 and 6
        // of the platform decode; the GL texture path (linear filtering, premultiplication) adds small rounding.
        const val MAX_RENDER_PROBE = 8
        const val MAX_BLOCK = 8
    }

    /** Every measurement is logged and checked before failing, so one run reports both tiles in full. */
    private val failures = mutableListOf<String>()
    private fun expect(ok: Boolean, message: String) { if (!ok) { failures += message; Log.e(TAG, "FAIL $message") } }
    private fun assertNoFailures() = assertTrue(failures.joinToString("\n"), failures.isEmpty())
    private val args = InstrumentationRegistry.getArguments()

    /** With -e topo50Dump true, writes [b] as PNG under the app's external files for desktop analysis. */
    private fun dump(name: String, b: Bitmap) {
        if (args.getString("topo50Dump") != "true") return
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "topo50").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun times(decode: () -> Topo50Tiles.Decoded) =
        (1..5).map { decode().also { d -> d.bitmap.recycle() }.millis }.sorted()
    private fun List<Double>.text() = "median %.1f ms (%s)".format(this[size / 2], joinToString { "%.1f".format(it) })

    /** One expected decode: its sampled texels, probe colours and bounds. */
    private class Expected(val kind: String, val maxRmse: Double, val maxProbe: Int, val probe: (Topo50Tiles.Probe) -> List<Int>)

    @Test fun platformDecodeIsFaithfulNearestChroma420() =
        checkPlatform(Expected("nearest", MAX_NEAREST_RMSE, MAX_NEAREST_PROBE) { it.nearest }, timed = true)

    private fun checkPlatform(e: Expected, timed: Boolean) {
        for (t in Topo50Tiles.TILES) {
            val avif = t.avif()
            val av1c = avif.indexOfSequence("av1C".toByteArray())
            assertEquals("${t.name}: av1C profile", 0, (avif[av1c + 5].toInt() and 255) ushr 5)
            assertEquals("${t.name}: av1C 8-bit, subsampling 1/1", 0b0000_1100, avif[av1c + 6].toInt() and 0b0111_1100)
            assertEquals("${t.name}: bytes as built", t.expected.getValue("avifBytes").jsonPrimitive.int, avif.size)
            val ref = Topo50Tiles.pixels(Topo50Tiles.imageDecoder(t.png()).bitmap)
            val want = Topo50Tiles.pixels(Topo50Tiles.imageDecoder(t.sample(e.kind)).bitmap)
            assertEquals(Topo50Tiles.SAMPLE.size, want.size)
            val first = Topo50Tiles.imageDecoder(avif)
            val bmp = first.bitmap
            assertEquals("${t.name}: mime", "image/avif", first.mime)
            assertEquals(512, bmp.width); assertEquals(512, bmp.height)
            val factory = Topo50Tiles.bitmapFactory(avif)
            assertEquals(512, factory.bitmap.width); assertEquals(512, factory.bitmap.height)
            if (timed) {
                Log.i(TAG, "API ${Build.VERSION.SDK_INT} ${Build.MODEL} ${t.name} ${t.sheet} ${avif.size} B; ImageDecoder ${bmp.config} " +
                    "${bmp.colorSpace?.name} hasAlpha=${bmp.hasAlpha()}; decode first %.1f ms, then ".format(first.millis) +
                    times { Topo50Tiles.imageDecoder(avif) }.text())
                Log.i(TAG, "${t.name} BitmapFactory ${factory.bitmap.config}; decode first %.1f ms, then ".format(factory.millis) +
                    times { Topo50Tiles.bitmapFactory(avif) }.text())
            }
            val px = Topo50Tiles.pixels(bmp)
            val fpx = Topo50Tiles.pixels(factory.bitmap)
            Log.i(TAG, "${t.name} BitmapFactory identical to ImageDecoder: ${fpx.contentEquals(px)}")
            dump("${t.name}-imagedecoder", bmp)
            for ((decoder, p) in listOf("ImageDecoder" to px, "BitmapFactory" to fpx)) checkDecode(t, decoder, p, e, want, ref)
            bmp.recycle(); factory.bitmap.recycle()
        }
        assertNoFailures()
    }

    private fun checkDecode(t: TestTile, decoder: String, px: IntArray, e: Expected, want: IntArray, ref: IntArray) {
        expect(px.all { it ushr 24 == 255 }, "${t.name}: $decoder output has non-opaque pixels")
        val vsWant = Topo50Tiles.error(Topo50Tiles.sample(px), want)
        val vsRef = Topo50Tiles.error(px, ref)
        val desk = t.expected.getValue("desktopVsReference").jsonObject
        Log.i(TAG, "${t.name} $decoder vs ${e.kind} 4:2:0 decode (${want.size} sampled texels): $vsWant; " +
            "vs lossless reference: $vsRef (desktop decode: RMSE ${desk["rmse"]}, max ${desk["max"]})")
        expect(vsWant.rmse <= e.maxRmse, "${t.name}: $decoder vs ${e.kind} $vsWant, limit RMSE ${e.maxRmse}")
        expect(vsRef.rmse <= MAX_REFERENCE_RMSE, "${t.name}: $decoder vs reference $vsRef, limit RMSE $MAX_REFERENCE_RMSE")
        var worst = 0
        for (p in t.probes) {
            val got = Topo50Tiles.rgb(px[p.y * 512 + p.x]); val exp = e.probe(p); val diff = Topo50Tiles.maxDiff(got, exp); worst = max(worst, diff)
            Log.i(TAG, "${t.name} $decoder ${p.what} (${p.x},${p.y}): ${e.kind} $exp decoded $got diff $diff; reference ${p.reference}")
            expect(diff <= e.maxProbe, "${t.name} $decoder ${p.what} (${p.x},${p.y}): ${e.kind} $exp decoded $got, limit ${e.maxProbe}")
        }
        Log.i(TAG, "${t.name} $decoder worst probe diff vs ${e.kind} $worst")
    }

    @Test fun mapLibreDrawsTileApiTopo50Layer() {
        val map = ImageryProbe.settledMap(rule, rule.activity)
        val hold = args.getString("topo50HoldMs")?.toLong() ?: 0
        try {
            for (t in Topo50Tiles.TILES) renderOne(map, t, hold)
            assertNoFailures()
        } finally {
            ImageryProbe.graph(rule.activity).tiles.startHttpForTest()
            MapLibre.setConnected(null)
        }
    }

    private fun renderOne(map: org.maplibre.android.maps.MapLibreMap, t: TestTile, holdMs: Long) {
        val avif = t.avif()
        val native = BuildConfig.NATIVE_AVIF
        val expectedBitmap = Topo50Tiles.imageDecoder(if (native) t.desktopFull(avif) else avif).bitmap
        val decoded = try {
            assertEquals("${t.name}: render oracle width", 512, expectedBitmap.width)
            assertEquals("${t.name}: render oracle height", 512, expectedBitmap.height)
            Topo50Tiles.pixels(expectedBitmap)
        } finally { expectedBitmap.recycle() }
        Log.i(TAG, "${t.name} renderer oracle=${if (native) "independent desktop bilinear PNG" else "platform AVIF decode"}")
        TileApiFixture(t.tile, avif, layer = "topo50", attribution = "LINZ Topo50 ${t.sheet}; CC BY 4.0; test fixture").use { fake ->
            val root = File(rule.activity.cacheDir, "topo50-proof-${System.nanoTime()}").apply { mkdirs() }
            val transport = OriginHttpTransport(fake.origin, true)
            val metadata = MetadataClient(transport, File(root, "metadata"))
            val release = metadata.refresh()
            val (lat, lon) = t.latLon(256.0, 256.0)
            val plan = AreaPlanner.plan(release.indices, AreaPlanner.bounds(Bounds(lon - 1e-5, lat - 1e-5, lon + 1e-5, lat + 1e-5)), t.tile.z..t.tile.z)
            val store = DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0)
            val areas = AreaStore(store, metadata)
            areas.install("topo50-test", "r1", plan, release)
            val served = AtomicInteger()
            val client = tileHttpClient(File(root, "cache"), fake.origin,
                InstalledTiles { r, l, tile -> served.incrementAndGet(); areas.resolve(r, l, tile) }, { false })
            try {
                MapLibre.setConnected(true)
                HttpRequestUtil.setOkHttpClient(client)
                val styleJson = wiredStyle(release, fake.origin)
                ImageryProbe.onMain { map.setMaxZoomPreference(20.0); map.setStyle(Style.Builder().fromJson(styleJson)) }
                val before = fake.requests.size
                checkProbes(map, t, decoded)
                checkBlocks(map, t, decoded, holdMs)
                assertTrue("no tile came from the installed area", served.get() > 0)
                assertEquals("server contacted after install", before, fake.requests.size)
            } finally {
                client.cache!!.close(); areas.close(); store.close()
            }
        }
    }

    /** The app's `topo-raster` style layer on a placeholder `topo` source, wired by LayerSources as MapHost does. */
    private fun wiredStyle(release: VerifiedRelease, origin: String): String {
        val bundled = rule.activity.assets.open("style/alidade.json").bufferedReader().use { it.readText() }
        val topoLayer = Json.parseToJsonElement(bundled).jsonObject.getValue("layers").jsonArray
            .single { it.jsonObject["id"]?.jsonPrimitive?.content == "topo-raster" }
        val base = """{"version":8,"sources":{"topo":{"type":"raster","tiles":[],"tileSize":256}},"layers":[""" +
            """{"id":"background","type":"background","paint":{"background-color":"#ff00ff"}},$topoLayer]}"""
        val wired = LayerSources.wireStyle(base, release, origin)
        val topo = Json.parseToJsonElement(wired).jsonObject.getValue("sources").jsonObject.getValue("topo").jsonObject
        assertEquals(512, topo.getValue("tileSize").jsonPrimitive.int)
        assertEquals("$origin/v1/r/device-r1/t/topo50/{z}/{x}/{y}", topo.getValue("tiles").jsonArray.single().jsonPrimitive.content)
        Log.i(TAG, "wired topo source $topo; layer $topoLayer")
        return wired
    }

    /** At z17 each texel is 16 dp, so a 3×3 px sample at its centre measures that texel alone. */
    private fun checkProbes(map: org.maplibre.android.maps.MapLibreMap, t: TestTile, decoded: IntArray) {
        for (p in t.probes) {
            val (lat, lon) = t.latLon(p.x + 0.5, p.y + 0.5)
            ImageryProbe.move(rule.activity, map, lat, lon, 17.0)
            val (sx, sy) = ImageryProbe.screen(map, lat, lon)
            val dec = Topo50Tiles.rgb(decoded[p.y * 512 + p.x])
            val got = ImageryProbe.untilRendered(map, sample = { ImageryProbe.rgb(it, sx, sy, 1).toList() }) { Topo50Tiles.maxDiff(it, dec) <= MAX_RENDER_PROBE }
            Log.i(TAG, "${t.name} render ${p.what} (${p.x},${p.y}) at $sx,$sy: decoded $dec desktop ${p.desktop} drew $got; " +
                "drawn-decoded ${Topo50Tiles.maxDiff(got, dec)} drawn-desktop ${Topo50Tiles.maxDiff(got, p.desktop)}")
            expect(Topo50Tiles.maxDiff(got, dec) <= MAX_RENDER_PROBE, "${t.name} render ${p.what}: decoded $dec, drew $got")
        }
    }

    /**
     * At z13 the tile is drawn at its native 1 texel per dp. Compares the inner 24×24 texels of every
     * fully visible 32×32 block with the same screen area, so placement and colour of the whole view count.
     */
    private fun checkBlocks(map: org.maplibre.android.maps.MapLibreMap, t: TestTile, decoded: IntArray, holdMs: Long) {
        val (clat, clon) = t.latLon(256.0, 256.0)
        ImageryProbe.move(rule.activity, map, clat, clon, 13.0)
        fun blocks(b: Bitmap): List<Triple<Pair<Int, Int>, List<Int>, List<Int>>> { val screen = Topo50Tiles.pixels(b); return (0 until 16).flatMap { by -> (0 until 16).mapNotNull { bx ->
            val (lat0, lon0) = t.latLon(bx * 32 + 4.0, by * 32 + 4.0); val (lat1, lon1) = t.latLon(bx * 32 + 28.0, by * 32 + 28.0)
            val (x0, y0) = ImageryProbe.screen(map, lat0, lon0); val (x1, y1) = ImageryProbe.screen(map, lat1, lon1)
            if (x0 < 0 || y0 < 0 || x1 > b.width || y1 > b.height) return@mapNotNull null
            val drawn = Topo50Tiles.mean(screen, b.width, x0, y0, x1, y1)
            val want = Topo50Tiles.mean(decoded, 512, bx * 32 + 4, by * 32 + 4, bx * 32 + 28, by * 32 + 28)
            Triple(bx to by, want, drawn)
        } } }
        val result = ImageryProbe.untilRendered(map, sample = ::blocks) { r -> r.isNotEmpty() && r.all { Topo50Tiles.maxDiff(it.second, it.third) <= MAX_BLOCK } }
        val worst = result.maxBy { Topo50Tiles.maxDiff(it.second, it.third) }
        Log.i(TAG, "${t.name} z13 ${result.size} blocks; worst ${worst.first} decoded ${worst.second} drew ${worst.third} " +
            "diff ${Topo50Tiles.maxDiff(worst.second, worst.third)}; mean diff %.2f".format(result.map { Topo50Tiles.maxDiff(it.second, it.third) }.average()))
        expect(result.size >= 50, "${t.name}: only ${result.size} tile blocks visible")
        expect(Topo50Tiles.maxDiff(worst.second, worst.third) <= MAX_BLOCK, "${t.name}: block ${worst.first} decoded ${worst.second} drew ${worst.third}")
        val shot = ImageryProbe.snapshot(map); dump("${t.name}-map-z13", shot); shot.recycle()
        if (holdMs > 0) { Log.i(TAG, "HOLD ${t.name} ${t.sheet} at z13 for $holdMs ms"); Thread.sleep(holdMs) }
    }

    private fun ByteArray.indexOfSequence(s: ByteArray) = (0..size - s.size).first { i -> s.indices.all { this[i + it] == s[it] } }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
