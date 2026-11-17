package nz.bushline.app.map

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.shell.Basemap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewCacheTest {
    @Test fun memoryPressureAndBackgroundingReleaseCacheWithoutRecyclingVisibleBitmap() {
        val key = PreviewRequest("{}", Basemap.Aerial, true, 0, 0, 0, 112, 72, 1f, 1080)
        val bitmap = Bitmap.createBitmap(112, 72, Bitmap.Config.ARGB_8888)
        try {
            for (level in listOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)) {
                PreviewBitmaps.put(key, bitmap)
                assertSame(bitmap, PreviewBitmaps[key])
                PreviewBitmaps.onTrimMemory(level)
                assertNull(PreviewBitmaps[key])
                assertFalse(bitmap.isRecycled)
                assertEquals(0, PreviewBitmaps.size())
            }
        } finally { PreviewBitmaps.evictAll(); bitmap.recycle() }
    }
    @Test fun bitmapRetentionIsBoundedAndEvictsLeastRecentlyUsedPreview() {
        val key = PreviewRequest("{}", Basemap.Aerial, true, 0, 0, 0, 512, 512, 1f, 1080)
        val bitmaps = List(3) { Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888) }
        PreviewBitmaps.evictAll()
        try {
            bitmaps.forEachIndexed { index, bitmap -> PreviewBitmaps.put(key.copy(latitude = index), bitmap) }
            assertNull(PreviewBitmaps[key])
            assertSame(bitmaps[1], PreviewBitmaps[key.copy(latitude = 1)])
            assertSame(bitmaps[2], PreviewBitmaps[key.copy(latitude = 2)])
            assertTrue(PreviewBitmaps.size() <= 2 * 1024 * 1024)
            assertTrue(bitmaps.none { it.isRecycled })
        } finally { PreviewBitmaps.evictAll(); bitmaps.forEach { it.recycle() } }
    }
}
