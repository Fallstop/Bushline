package nz.bushline.app.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.map.LayerFiles
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.UserLayer
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** Preview and rendering must apply the camera's orientation in exactly the
 * same way. The original .img layers were aligned in raw pixel orientation. */
object ImagePin {
    private const val MAX_BYTES = 40L * 1024 * 1024
    private const val EDGE = 2048
    const val EXTENSION = "upright"

    fun preview(context: Context, uri: Uri): Bitmap? = runCatching {
        decode(ImageDecoder.createSource(context.contentResolver, uri), 1600)
    }.getOrNull()

    fun read(file: File): Bitmap? = runCatching {
        decode(ImageDecoder.createSource(file), EDGE)
    }.getOrNull()

    private fun decode(source: ImageDecoder.Source, edge: Int) =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = info.size
            require(minOf(size.width, size.height) > 1)
            val ratio = minOf(1.0, edge.toDouble() / maxOf(size.width, size.height))
            decoder.setTargetSize(maxOf(1, (size.width * ratio).roundToInt()), maxOf(1, (size.height * ratio).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }

    suspend fun pin(context: Context, uri: Uri, name: String, corners: List<LatLon>): UserLayer? = withContext(Dispatchers.IO) {
        if (!validImageCorners(corners)) return@withContext null
        val id = UUID.randomUUID().toString()
        val file = File(LayerFiles.dir(context).apply { mkdirs() }, "$id.$EXTENSION")
        val ok = runCatching {
            val stream = requireNotNull(context.contentResolver.openInputStream(uri))
            stream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        check(n > 0 && total <= MAX_BYTES) { "Image too large" }
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            // Check the actual local copy, even when a cloud picker returned
            // a valid thumbnail. Keep at most the original number of bytes.
            val bitmap = requireNotNull(read(file))
            try {
                if (file.length() > (4L shl 20)) compact(file, bitmap)
            } finally { bitmap.recycle() }
            true
        }.getOrDefault(false)
        if (!ok) { file.delete(); return@withContext null }
        UserLayer(id, name.trim().ifBlank { "Pinned image" }, UserLayer.Kind.IMAGE, file = file.name,
            corners = corners.map(Pt::of), opacity = 0.75f)
    }

    /** A large scan can be much bigger than the texture MapLibre uses.
     * Even lossless codecs may round premultiplied alpha differently.
     * Keep a smaller copy only after comparing the actual decoded pixels. */
    internal fun compact(file: File, bitmap: Bitmap) {
        val temp = File(file.path + ".tmp")
        try {
            temp.outputStream().use { out ->
                val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.WEBP_LOSSLESS
                if (!bitmap.compress(format, 60, out)) return
                if (temp.length() !in 1 until file.length()) return
                out.fd.sync()
            }
            val candidate = read(temp) ?: return
            val matches = try { bitmap.sameAs(candidate) } finally { candidate.recycle() }
            if (matches) temp.renameTo(file)
        } catch (_: java.io.IOException) {
            // Leave the original in place.
        } finally { temp.delete() }
    }
}
