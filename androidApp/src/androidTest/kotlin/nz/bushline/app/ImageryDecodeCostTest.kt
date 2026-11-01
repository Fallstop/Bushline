package nz.bushline.app

import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.imagery.PmTilesIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/**
 * Decodes every stored tile with the call MapLibre 13.7.1 makes (BitmapFactory.decodeByteArray,
 * default options) and logs per-tile cost. Measured on whatever device runs it; not a battery figure.
 */
@RunWith(AndroidJUnit4::class)
class ImageryDecodeCostTest {
    @Test fun everyTileDecodesAndHiddenColourStaysDark() {
        val m = ImageryProbe.bundledManifest()
        assumeTrue("build has no imagery", m != null)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(ctx.cacheDir, "decode-cost.pmtiles")
        ctx.assets.open("imagery/${m!!.sha256}.pmtiles").use { i -> f.outputStream().use { i.copyTo(it) } }
        val index = PmTilesIndex.open(f)
        val times = mutableListOf<Double>()
        var leaked = 0L
        var transparent = 0L
        var hiddenSum = 0L
        index.forEachBody { body ->
            val t0 = SystemClock.elapsedRealtimeNanos()
            val bmp = BitmapFactory.decodeByteArray(body, 0, body.size)
            times += (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
            assertNotNull("platform decoder returned no bitmap", bmp)
            assertEquals(m.component.tileSize, bmp.width)
            assertTrue("decoded bitmap with alpha is not premultiplied", !bmp.hasAlpha() || bmp.isPremultiplied)
            // Raw storage: premultiplied pixels with alpha 0 must hold RGB 0, or GL filtering would bleed colour.
            val raw = ByteBuffer.allocate(bmp.byteCount).also { bmp.copyPixelsToBuffer(it) }.array()
            for (i in raw.indices step 4) if (raw[i + 3].toInt() == 0) {
                transparent++
                val sum = (raw[i].toInt() and 0xff) + (raw[i + 1].toInt() and 0xff) + (raw[i + 2].toInt() and 0xff)
                if (sum != 0) leaked++
                hiddenSum += sum
            }
            bmp.recycle()
        }
        f.delete()
        val sorted = times.sorted()
        Log.i(
            AvifRenderProofTest.TAG,
            "decode API ${Build.VERSION.SDK_INT} ${Build.MODEL} ${Build.SUPPORTED_ABIS.first()}: ${times.size} tiles, " +
                "median ${"%.2f".format(sorted[sorted.size / 2])} ms, p95 ${"%.2f".format(sorted[(sorted.size * 95) / 100])} ms, " +
                "max ${"%.2f".format(sorted.last())} ms, first ${"%.2f".format(times.first())} ms, total ${"%.0f".format(times.sum())} ms; " +
                "alpha-0 px $transparent, $leaked holding colour, mean hidden RGB ${"%.2f".format(hiddenSum / 3.0 / transparent)}",
        )
        // Some platform decoders keep colour in alpha-0 pixels of "premultiplied" bitmaps, which MapLibre's
        // filtering then bleeds into edge texels; the pack keeps that colour near black so it cannot show.
        assertTrue("hidden colour too bright", hiddenSum / 3.0 / transparent < 12)
    }
}
