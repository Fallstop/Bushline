package nz.bushline.app

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import nz.bushline.app.library.ImagePin
import nz.bushline.app.map.LayerFiles
import nz.bushline.app.map.UserOverlays
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.UserLayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImagePinTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val corners = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.1), LatLon(-41.1, 173.1), LatLon(-41.1, 173.0))

    @Test fun photoOrientationMatchesThePreviewWhileOlderImagesKeepTheirAlignment() = runBlocking {
        val file = File.createTempFile("bushline", ".img", context.cacheDir)
        var copy: File? = null
        try {
            val source = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.BLUE)
            android.graphics.Canvas(source).drawRect(0f, 0f, 60f, 80f, android.graphics.Paint().apply { color = Color.RED })
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            source.recycle()
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val uri = Uri.fromFile(file)
            val preview = checkNotNull(ImagePin.preview(context, uri))
            val layer = checkNotNull(ImagePin.pin(context, uri, "  Guide  ", corners))
            val dir = LayerFiles.dir(context)
            copy = File(dir, checkNotNull(layer.file))
            val shown = UserOverlays.decodeImages(listOf(layer), dir).getValue(layer.id)
            assertEquals("Guide", layer.name)
            assertEquals(80, shown.width)
            assertEquals(120, shown.height)
            assertTrue(preview.sameAs(shown))
            assertTrue(Color.red(shown.getPixel(40, 20)) > 220)
            assertTrue(Color.blue(shown.getPixel(40, 100)) > 220)
            val old = UserLayer("legacy", "Legacy", UserLayer.Kind.IMAGE, file = file.name)
            val raw = UserOverlays.decodeImages(listOf(old), context.cacheDir).getValue(old.id)
            assertEquals(120, raw.width)
            assertEquals(80, raw.height)
            for (bitmap in listOf(preview, shown, raw)) bitmap.recycle()
        } finally {
            file.delete()
            copy?.delete()
        }
    }

    @Test fun aLargeScanCanShrinkWithoutChangingPixelsOrAlpha() = runBlocking {
        val file = File.createTempFile("bushline", ".png", context.cacheDir)
        var copy: File? = null
        try {
            val source = Bitmap.createBitmap(3072, 1536, Bitmap.Config.ARGB_8888)
            source.eraseColor(0x804080c0.toInt())
            android.graphics.Canvas(source).drawLine(0f, 0f, 3072f, 1536f,
                android.graphics.Paint().apply { color = Color.BLACK; strokeWidth = 14f })
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            source.recycle()
            // A long trailer needn't be carried around with the rendered map.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(5L shl 20) }
            val before = checkNotNull(ImagePin.read(file))
            val layer = checkNotNull(ImagePin.pin(context, Uri.fromFile(file), "", corners))
            copy = File(LayerFiles.dir(context), checkNotNull(layer.file))
            assertTrue(copy.length() in 1 until file.length())
            assertFalse(File(copy.path + ".tmp").exists())
            val after = checkNotNull(ImagePin.read(copy))
            assertEquals(2048, after.width)
            assertEquals(1024, after.height)
            assertTrue(before.sameAs(after))
            assertEquals(128, Color.alpha(after.getPixel(50, 600)))
            before.recycle()
            after.recycle()
        } finally {
            file.delete()
            copy?.delete()
        }
    }

    @Test fun invalidDataCreatesNoLayer() = runBlocking {
        val file = File.createTempFile("bushline", ".jpg", context.cacheDir)
        try {
            file.writeText("missing data")
            val uri = Uri.fromFile(file)
            val dir = LayerFiles.dir(context)
            val before = dir.list().orEmpty().toSet()
            assertNull(ImagePin.preview(context, uri))
            assertNull(ImagePin.pin(context, uri, "Broken", corners))
            assertNull(ImagePin.pin(context, uri, "Folded", corners.reversed()))
            assertEquals(before, dir.list().orEmpty().toSet())
        } finally { file.delete() }
    }
}
