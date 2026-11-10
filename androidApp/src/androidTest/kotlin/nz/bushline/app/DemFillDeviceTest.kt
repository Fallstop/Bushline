package nz.bushline.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.tileapi.DemFill
import nz.bushline.shared.elevation.DemEncoding
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** A real coastal DEM tile through MapLibre 13.7.1's decode call (BitmapFactory.decodeByteArray, default options). */
@RunWith(AndroidJUnit4::class)
class DemFillDeviceTest {
    private val tile = InstrumentationRegistry.getInstrumentation().context.assets.open("elevation/12-4038-2558.webp").use { it.readBytes() }
    private val mapbox = DemEncoding(-10000.0, 0.1)
    private val sea = DemFill.seaLevel(mapbox)

    /** RGBA bytes exactly as MapLibre copies them into its DEM texture. */
    private fun asMapLibreSees(bytes: ByteArray): ByteArray {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        try {
            assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
            return ByteBuffer.allocate(bitmap.byteCount).also { bitmap.copyPixelsToBuffer(it) }.array()
        } finally { bitmap.recycle() }
    }
    private fun height(raw: ByteArray, i: Int) = mapbox.height(((raw[i].toInt() and 0xff) shl 16) or ((raw[i + 1].toInt() and 0xff) shl 8) or (raw[i + 2].toInt() and 0xff))

    @Test fun unfilledNoDataReachesMapLibreAsMinusTenKilometres() {
        val raw = asMapLibreSees(tile)
        val noData = raw.indices.step(4).filter { raw[it + 3].toInt() == 0 }
        assertTrue("fixture has no no-data", noData.size > raw.size / 8)
        noData.forEach { assertEquals(-10000.0, height(raw, it), 1e-9) }
    }

    @Test fun filledTileDrawsSeaLevelAndKeepsEveryHeight() {
        val original = BitmapFactory.decodeByteArray(tile, 0, tile.size, BitmapFactory.Options().apply { inPremultiplied = false })
        val argb = IntArray(512 * 512).also { original.getPixels(it, 0, 512, 0, 0, 512, 512) }
        original.recycle()
        val times = (1..5).map {
            val t0 = SystemClock.elapsedRealtimeNanos()
            DemFill.png(tile, sea)!!
            (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        }.sorted()
        val filled = DemFill.png(tile, sea)!!
        val raw = asMapLibreSees(filled)
        for (p in argb.indices) {
            val i = p * 4
            assertEquals(255, raw[i + 3].toInt() and 0xff)
            val want = if (argb[p] ushr 24 == 0xFF) mapbox.height(argb[p]) else 0.0
            assertEquals("pixel $p", want, height(raw, i), 1e-6)
        }
        Log.i("DemFill", "API ${Build.VERSION.SDK_INT} ${Build.MODEL}: fill ${tile.size} B webp -> ${filled.size} B png, median ${"%.1f".format(times[2])} ms, max ${"%.1f".format(times.last())} ms")
    }

    @Test fun opaqueTileIsPassedThrough() {
        val bitmap = Bitmap.createBitmap(IntArray(512 * 512) { 0xFF0186A0.toInt() + it % 7 }, 512, 512, Bitmap.Config.ARGB_8888)
        val png = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        assertNull(DemFill.png(png, sea))
    }
}
