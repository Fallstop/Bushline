package nz.bushline.app.map

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.LruCache

/** This cache holds bitmap data only. The shared native renderer has its own short idle timeout. */
internal object PreviewBitmaps : LruCache<PreviewRequest, Bitmap>(2 * 1024 * 1024), ComponentCallbacks2 {
    private var attached = false

    @Synchronized fun attach(context: Context) {
        if (!attached) {
            context.applicationContext.registerComponentCallbacks(this)
            attached = true
        }
    }

    override fun sizeOf(key: PreviewRequest, value: Bitmap) = value.allocationByteCount

    override fun onConfigurationChanged(newConfig: Configuration) = evictAll()

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = evictAll()

    override fun onTrimMemory(level: Int) {
        // Composition may still display a bitmap, so eviction must never recycle its storage.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) evictAll()
    }
}
