package nz.bushline.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.shared.tileapi.Tile
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import kotlin.math.*

/** The two LINZ Topo50 test tiles in androidTest assets/topo50 (provenance in its README). */
object Topo50Tiles {
    /** A texel, with its colour in the desktop decode, the nearest-chroma decode and the lossless reference. */
    data class Probe(val what: String, val x: Int, val y: Int, val desktop: List<Int>, val nearest: List<Int>, val reference: List<Int>)
    data class TestTile(val sheet: String, val tile: Tile, private val probeNames: List<Pair<String, Pair<Int, Int>>>) {
        val name = "${tile.z}-${tile.x}-${tile.y}"
        fun avif() = asset("$name.avif")
        fun png() = asset("$name.png")
        /** Full 512px bilinear decode, independent of Android's AVIF decoder; the old desktop PNG is sparse. */
        fun desktopFull(avif: ByteArray): ByteArray {
            val reference = DESKTOP_FULL.getValue("tiles").jsonObject.getValue(name).jsonObject
            fun hash(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(hash(avif) == reference.getValue("avifSha256").jsonPrimitive.content) { "$name: AVIF no longer matches desktop reference" }
            return asset("$name-desktop-full.png").also { png ->
                check(hash(png) == reference.getValue("pngSha256").jsonPrimitive.content) { "$name: desktop reference PNG changed" }
            }
        }
        /** The desktop decode (bilinear chroma) or `avifdec -u nearest` at [SAMPLE] texels, as a [SAMPLE_N]² PNG. */
        fun sample(kind: String) = asset("$name-$kind.png")
        val expected by lazy { EXPECTED.getValue("tiles").jsonObject.getValue(name).jsonObject }
        val probes by lazy {
            val colours = expected.getValue("probes").jsonArray.associate { e ->
                val o = e.jsonObject
                fun c(k: String) = o.getValue(k).jsonArray.map { it.jsonPrimitive.int }
                (o.getValue("x").jsonPrimitive.int to o.getValue("y").jsonPrimitive.int) to Triple(c("desktop"), c("nearest"), c("reference"))
            }
            probeNames.map { (what, xy) -> val (d, n, r) = colours.getValue(xy); Probe(what, xy.first, xy.second, d, n, r) }
        }

        /** Latitude and longitude of a position in tile pixels; texel (x, y) has its centre at x + 0.5, y + 0.5. */
        fun latLon(px: Double, py: Double): Pair<Double, Double> {
            val n = (1 shl tile.z).toDouble()
            val wx = (tile.x + px / 512) / n
            val wy = (tile.y + py / 512) / n
            return atan(sinh(PI * (1 - 2 * wy))) * 180 / PI to wx * 360 - 180
        }
    }

    // Picked on the desktop: thin (1-2 px) coloured features where q75 4:4:4 is within 6 of the reference
    // and q75 4:2:0 is 30 or more away, so chroma upsampling and YUV-to-RGB conversion show most here.
    val TILES = listOf(
        TestTile("BX15 v1-09", Tile(13, 7967, 5200), listOf(
            "blue glacier contour" to (98 to 385), "blue contour" to (220 to 276), "blue contour" to (168 to 262),
            "black label 'R'" to (491 to 141), "black label 'Po'" to (361 to 432), "brown rock contour" to (287 to 241),
            "brown contour" to (413 to 474), "dark green label 'g'" to (448 to 163))),
        TestTile("BQ31 v2-04", Tile(13, 8073, 5129), listOf(
            "black label 'P'" to (44 to 329), "black label 'oria'" to (198 to 314), "blue italic label 'Ba'" to (430 to 300),
            "blue italic label 'Ba'" to (475 to 190), "thin brown contour" to (314 to 405), "brown contour" to (267 to 317),
            "thin green line" to (98 to 401), "thin green line" to (109 to 460))),
    )

    /** Written by tooling/topo50-codec/android_tiles.py with the AVIFs and desktop samples. */
    val EXPECTED by lazy { Json.parseToJsonElement(asset("expected.json").decodeToString()).jsonObject }

    private val DESKTOP_FULL by lazy { Json.parseToJsonElement(asset("desktop-full-reference.json").decodeToString()).jsonObject }

    const val SAMPLE_N = 128
    /** Sample pixel (i, j) is texel (4i + j % 4, 4j + i % 4): every 4 × 4 phase equally, so both texels of each chroma pair count. */
    val SAMPLE = IntArray(SAMPLE_N * SAMPLE_N) { k -> val i = k % SAMPLE_N; val j = k / SAMPLE_N; (4 * j + i % 4) * 512 + 4 * i + j % 4 }
    fun sample(px: IntArray) = IntArray(SAMPLE.size) { px[SAMPLE[it]] }

    fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("topo50/$name").use { it.readBytes() }

    class Decoded(val bitmap: Bitmap, val mime: String, val millis: Double)

    fun imageDecoder(bytes: ByteArray): Decoded {
        var mime = ""
        val start = SystemClock.elapsedRealtimeNanos()
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            mime = info.mimeType
        }
        return Decoded(bmp, mime, (SystemClock.elapsedRealtimeNanos() - start) / 1e6)
    }

    fun bitmapFactory(bytes: ByteArray): Decoded {
        val start = SystemClock.elapsedRealtimeNanos()
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("BitmapFactory returned null")
        return Decoded(bmp, "", (SystemClock.elapsedRealtimeNanos() - start) / 1e6)
    }

    fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    fun rgb(c: Int) = listOf(Color.red(c), Color.green(c), Color.blue(c))

    /** Whole-image RGB error in 0-255 units, as docs/topo50-codec.md measures it. */
    data class Error(val rmse: Double, val mae: Double, val max: Int, val over8Percent: Double) {
        override fun toString() = "RMSE %.2f MAE %.2f max %d >8: %.2f%%".format(rmse, mae, max, over8Percent)
    }

    fun error(a: IntArray, b: IntArray): Error {
        require(a.size == b.size)
        var sq = 0.0; var abs = 0L; var max = 0; var over = 0
        for (i in a.indices) {
            var px = 0
            for (shift in intArrayOf(16, 8, 0)) {
                val d = abs(((a[i] shr shift) and 255) - ((b[i] shr shift) and 255))
                sq += d * d; abs += d; px = max(px, d)
            }
            max = max(max, px); if (px > 8) over++
        }
        val n = a.size * 3.0
        return Error(sqrt(sq / n), abs / n, max, over * 100.0 / a.size)
    }

    fun maxDiff(a: List<Int>, b: List<Int>) = (0..2).maxOf { abs(a[it] - b[it]) }

    /** Mean RGB of texels [x0, x1) × [y0, y1). */
    fun mean(px: IntArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int): List<Int> {
        val s = LongArray(3); var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val c = px[y * width + x]; s[0] += Color.red(c); s[1] += Color.green(c); s[2] += Color.blue(c); n++
        }
        return s.map { (it / n).toInt() }
    }
}
