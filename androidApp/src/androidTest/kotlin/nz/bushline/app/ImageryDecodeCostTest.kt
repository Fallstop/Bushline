package nz.bushline.app

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/**
 * Decodes every published aerial test tile with the call MapLibre 13.7.1 makes (BitmapFactory.decodeByteArray,
 * default options) and logs per-tile cost. Measured on whatever device runs it; not a battery figure.
 */
@RunWith(AndroidJUnit4::class)
class ImageryDecodeCostTest {
    @Test fun everyTileDecodesAndHiddenColourStaysDark() {
        val times = mutableListOf<Double>()
        var transparent = 0L
        var hiddenSum = 0L
        for (t in AerialTiles.ALL) {
            val body = AerialTiles.bytes(t)
            repeat(5) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                val bmp = AerialTiles.decode(body)
                times += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                assertEquals(512, bmp.width); assertEquals(512, bmp.height)
                assertTrue("decoded bitmap with alpha is not premultiplied", !bmp.hasAlpha() || bmp.isPremultiplied)
                if (it == 0) {
                    // Raw storage: premultiplied pixels with alpha 0 must hold RGB 0, or GL filtering would bleed colour.
                    val raw = ByteBuffer.allocate(bmp.byteCount).also { b -> bmp.copyPixelsToBuffer(b) }.array()
                    for (i in raw.indices step 4) if (raw[i + 3].toInt() == 0) {
                        transparent++
                        hiddenSum += (raw[i].toInt() and 0xff) + (raw[i + 1].toInt() and 0xff) + (raw[i + 2].toInt() and 0xff)
                    }
                }
                bmp.recycle()
            }
        }
        val sorted = times.sorted()
        Log.i(AvifRenderProofTest.TAG, "decode API ${Build.VERSION.SDK_INT} ${Build.MODEL} ${Build.SUPPORTED_ABIS.first()}: ${AerialTiles.ALL.size} tiles × 5, " +
            "median ${"%.2f".format(sorted[sorted.size / 2])} ms, p95 ${"%.2f".format(sorted[sorted.size * 95 / 100])} ms, max ${"%.2f".format(sorted.last())} ms; " +
            "land tiles median ${"%.2f".format(times.takeLast(10).sorted()[5])} ms; alpha-0 px $transparent, mean hidden RGB ${"%.2f".format(hiddenSum / 3.0 / transparent)}")
        // The corner tile's uncovered part (about 16% of it) must decode as transparent.
        assertTrue("no transparent pixels decoded: $transparent", transparent > 512 * 512 / 10)
        assertTrue("hidden colour too bright", hiddenSum / 3.0 / transparent < 12)
    }
}
