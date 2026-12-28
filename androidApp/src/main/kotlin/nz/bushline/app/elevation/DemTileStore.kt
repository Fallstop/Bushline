package nz.bushline.app.elevation

import android.graphics.BitmapFactory
import android.util.LruCache
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.elevation.DemFetch
import nz.bushline.shared.elevation.DemTile
import nz.bushline.shared.elevation.DemTiles
import nz.bushline.shared.tileapi.CellIndex
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.CancellationException

/**
 * Elevation tiles of one release layer, fetched through the map's own HTTP client so its interceptor
 * applies: installed areas first, the live server only when online. Decoded tiles are kept in a
 * small LRU shared by every profile of that layer.
 */
class DemTileStore(
    private val http: OkHttpClient,
    private val origin: String,
    private val index: CellIndex,
    private val encoding: DemEncoding,
    maxTiles: Int = PREFETCH,
) : DemTiles {
    val layer get() = index.layer
    private val decoded = LruCache<Long, DemFetch.Found>(
        minOf(maxTiles, (PREFETCH * 512 * 512 / layer.tileSize / layer.tileSize).coerceAtLeast(1))
    )
    // Authoritative no-data replies are immutable. Keep them separately so
    // a coastal route cannot evict useful height grids with empty tiles.
    private val empty = LruCache<Long, Boolean>(64)

    /** As [fetch], but from this phone alone, whatever the network. */
    val here = DemTiles { z, x, y -> fetch(z, x, y, CacheControl.FORCE_CACHE) }

    override fun fetch(z: Int, x: Int, y: Int): DemFetch = fetch(z, x, y, null)

    private fun fetch(z: Int, x: Int, y: Int, from: CacheControl?): DemFetch {
        if (layer.tileSize !in 1..4096) return DemFetch.Unavailable
        val key = (z.toLong() shl 58) or (x.toLong() shl 29) or y.toLong()
        decoded.get(key)?.let { return it }
        if (empty.get(key) != null) return DemFetch.Empty
        val url = origin + layer.tiles.first().replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        val bytes = try {
            http.newCall(Request.Builder().url(url).tag(CellIndex::class.java, index).apply { from?.let(::cacheControl) }.build()).execute().use { r ->
                when {
                    r.code == 204 -> { empty.put(key, true); return DemFetch.Empty }
                    !r.isSuccessful -> return DemFetch.Unavailable
                    else -> r.body?.bytes() ?: return DemFetch.Unavailable
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            // A corrupt installed archive fails the interceptor's checks; the profile shows a gap, not a crash.
            return DemFetch.Unavailable
        }
        // 204 is how "no tile here" is said; an empty 200 is a truncated response.
        if (bytes.isEmpty()) return DemFetch.Unavailable
        // Alpha is a validity mask. Avoid multiplying (and un-multiplying)
        // every colour channel when all partial pixels are discarded.
        val options = BitmapFactory.Options().apply { inPremultiplied = false }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return DemFetch.Unavailable
        try {
            val size = layer.tileSize
            if (bitmap.width != size || bitmap.height != size) return DemFetch.Unavailable
            val tile = DemTile.decodeRows(size, encoding) { row, count, dst ->
                bitmap.getPixels(dst, 0, size, 0, row, size, count)
            }
            return DemFetch.Found(tile).also { decoded.put(key, it) }
        } finally { bitmap.recycle() }
    }

    val capacity: Int get() = decoded.maxSize()

    fun clear() { decoded.evictAll(); empty.evictAll() }

    companion object { const val PREFETCH = 16 }
}
