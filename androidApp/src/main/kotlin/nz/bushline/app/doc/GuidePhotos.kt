package nz.bushline.app.doc

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import nz.bushline.app.download.sha256
import nz.bushline.shared.doc.GuideImage
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * DOC guide photos, fetched on demand from Bushline's server. Each file is named by its SHA-256, so
 * what arrives is checked against its name before it is kept or shown. Verified files stay in a disk
 * cache of at most [diskBudget] bytes, oldest use evicted first; nothing here is kept for offline.
 * Synchronous IO API: call off the main thread.
 */
class PhotoCache(private val dir: File, private val origin: String?, private val http: () -> OkHttpClient,
                 private val diskBudget: Long = 48L * 1024 * 1024) {
    /** The photo's verified bytes from the cache or the server, or null when neither has them. */
    @Throws(IOException::class)
    fun bytes(image: GuideImage): ByteArray? {
        val sha = image.sha256 ?: return null
        val file = File(dir.apply { mkdirs() }, "$sha.avif")
        if (file.isFile) {
            val kept = file.readBytes()
            if (sha256(kept) == sha) { file.setLastModified(System.currentTimeMillis()); return kept }
            file.delete()
        }
        val base = origin ?: return null
        val fetched = http().newCall(Request.Builder().url(base + image.url).build()).execute().use { r ->
            if (r.code != 200) return null
            val body = r.body ?: return null
            if (body.contentLength() > LIMIT) return null
            body.byteStream().use { input -> input.readNBytes(LIMIT + 1) }
        }
        if (fetched.size > LIMIT || sha256(fetched) != sha) throw IOException("Photo ${image.url} does not match its hash")
        // Named for this download alone: two loads of one photo at once never write the same partial file.
        val part = File.createTempFile("$sha.avif~", "~part", dir)
        part.writeBytes(fetched)
        if (!part.renameTo(file)) part.delete()
        trim()
        return fetched
    }

    @Synchronized private fun trim() {
        // A partial file older than any download could take was left by one that never finished.
        val stale = System.currentTimeMillis() - 10 * 60 * 1000L
        dir.listFiles { f -> f.name.endsWith("~part") && f.lastModified() < stale }.orEmpty().forEach { it.delete() }
        val files = dir.listFiles { f -> f.name.endsWith(".avif") }.orEmpty().sortedByDescending { it.lastModified() }
        var total = 0L
        files.forEach { f -> total += f.length(); if (total > diskBudget) f.delete() }
    }

    private companion object { const val LIMIT = 4 * 1024 * 1024 }
}

/** Decoded photos for the screen, sized to where they are drawn and held in a small memory cache. */
class GuidePhotos(private val cache: PhotoCache) {
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    // A strip of thumbnails should not open a dozen connections beside the map's tile requests.
    private val gate = Semaphore(4)

    /** [image] at most [widthPx] wide if it is already decoded in memory; never fetches or decodes. */
    fun peek(image: GuideImage, widthPx: Int): Bitmap? = memory.get("${image.url}@${widthPx.coerceIn(1, image.w)}")

    /** [image] at most [widthPx] wide, or null when it cannot be had or decoded; a missing photo just does not show. */
    suspend fun load(image: GuideImage, widthPx: Int): Bitmap? {
        val width = widthPx.coerceIn(1, image.w)
        val key = "${image.url}@$width"
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                try {
                    val bytes = cache.bytes(image) ?: return@withPermit null
                    decode(bytes, width)?.also { memory.put(key, it) }
                } catch (e: Exception) {
                    Log.w(TAG, "Photo ${image.url} not shown: ${e.message}")
                    null
                }
            }
        }
    }

    private fun decode(bytes: ByteArray, width: Int): Bitmap? =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val w = info.size.width
            if (w > width) decoder.setTargetSize(width, (info.size.height.toLong() * width / w).toInt().coerceAtLeast(1))
        }

    private companion object { const val TAG = "GuidePhotos" }
}
