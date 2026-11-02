package nz.bushline.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.shared.tileapi.Tile
import java.nio.ByteBuffer
import kotlin.math.*

/** The two LINZ Topo50 test tiles in androidTest assets/topo50 (provenance in its README). */
object Topo50Tiles {
    data class Probe(val what: String, val x: Int, val y: Int)
    data class TestTile(val sheet: String, val tile: Tile, val probes: List<Probe>) {
        val name = "${tile.z}-${tile.x}-${tile.y}"
        fun avif() = asset("$name.avif")
        fun png() = asset("$name.png")

        /** Latitude and longitude of a position in tile pixels; texel (x, y) has its centre at x + 0.5, y + 0.5. */
        fun latLon(px: Double, py: Double): Pair<Double, Double> {
            val n = (1 shl tile.z).toDouble()
            val wx = (tile.x + px / 512) / n
            val wy = (tile.y + py / 512) / n
            return atan(sinh(PI * (1 - 2 * wy))) * 180 / PI to wx * 360 - 180
        }
    }

    // Picked on the desktop: thin (1-2 px) features where q75 4:4:4 is within 6 of the reference
    // and q75 4:2:0 is 30 or more away, so a decoder that drops or mangles chroma fails here.
    val TILES = listOf(
        TestTile("BX15 v1-09", Tile(13, 7967, 5200), listOf(
            Probe("blue glacier contour", 98, 385), Probe("blue contour", 220, 276), Probe("blue contour", 168, 262),
            Probe("black label 'R'", 491, 141), Probe("black label 'Po'", 361, 432), Probe("brown rock contour", 287, 241),
            Probe("brown contour", 413, 474), Probe("dark green label 'g'", 448, 163))),
        TestTile("BQ31 v2-04", Tile(13, 8073, 5129), listOf(
            Probe("black label 'P'", 44, 329), Probe("black label 'oria'", 198, 314), Probe("blue italic label 'Ba'", 430, 300),
            Probe("blue italic label 'Ba'", 475, 190), Probe("thin brown contour", 314, 405), Probe("brown contour", 267, 317),
            Probe("thin green line", 98, 401), Probe("thin green line", 109, 460))),
    )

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
