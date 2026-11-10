package nz.bushline.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class)
class PlatformAvifProbeTest {
    @Test fun comparePlatformDecoders() {
        val bytes = AerialTiles.bytes(AerialTiles.CORNER)
        for (decoder in listOf("BitmapFactory", "ImageDecoder")) repeat(3) {
            val start = SystemClock.elapsedRealtimeNanos()
            val bitmap: Bitmap = if (decoder == "BitmapFactory") BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                else ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, _, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            Log.i("BushlineAvifProbe", "$decoder run=$it ms=$elapsed config=${bitmap.config} colorSpace=${bitmap.colorSpace} alpha=${bitmap.hasAlpha()} transparent=${pixels.count { p -> p ushr 24 == 0 }} bytes=${bitmap.byteCount}")
            bitmap.recycle()
        }
    }
}
