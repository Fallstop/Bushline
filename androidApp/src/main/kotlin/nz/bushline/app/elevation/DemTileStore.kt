package nz.bushline.app.elevation

import android.graphics.BitmapFactory
import android.util.LruCache
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.elevation.DemFetch
import nz.bushline.shared.elevation.DemTile
import nz.bushline.shared.elevation.DemTiles
import nz.bushline.shared.tileapi.Layer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Elevation tiles of one release layer, fetched through the map's own HTTP client so its interceptor
 * applies: installed areas first, the live server only when online. Decoded tiles are kept in a
 * small LRU shared by every profile of that layer.
 */
class DemTileStore(
    private val http: OkHttpClient,
    private val origin: String,
    val layer: Layer,
    private val encoding: DemEncoding,
    maxTiles: Int = 24,
) : DemTiles {
    private val decoded = object : LruCache<Long, DemTile>(maxTiles) {}

    override fun fetch(z: Int, x: Int, y: Int): DemFetch {
        val key = (z.toLong() shl 58) or (x.toLong() shl 29) or y.toLong()
        decoded.get(key)?.let { return DemFetch.Found(it) }
        val url = origin + layer.tiles.first().replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        val bytes = try {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                when {
                    r.code == 204 -> return DemFetch.Empty
                    !r.isSuccessful -> return DemFetch.Unavailable
                    else -> r.body?.bytes() ?: return DemFetch.Unavailable
                }
            }
        } catch (_: IOException) { return DemFetch.Unavailable }
        if (bytes.isEmpty()) return DemFetch.Empty
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return DemFetch.Unavailable
        try {
            val size = layer.tileSize
            if (bitmap.width != size || bitmap.height != size) return DemFetch.Unavailable
            val argb = IntArray(size * size)
            // getPixels returns unpremultiplied colours, so opaque pixels keep their exact RGB.
            bitmap.getPixels(argb, 0, size, 0, 0, size, size)
            return DemFetch.Found(DemTile.decode(argb, size, encoding).also { decoded.put(key, it) })
        } finally { bitmap.recycle() }
    }

    /** Warms the cache with up to its capacity of tiles, several at once; the sampler then reads them in order. */
    fun prefetch(tiles: List<Triple<Int, Int, Int>>, parallel: Int = 6) {
        val wanted = tiles.distinct().take(decoded.maxSize())
        if (wanted.size <= 1) return
        val pool = java.util.concurrent.Executors.newFixedThreadPool(parallel.coerceAtMost(wanted.size))
        try { pool.invokeAll(wanted.map { (z, x, y) -> java.util.concurrent.Callable { fetch(z, x, y) } }) } finally { pool.shutdown() }
    }
}
