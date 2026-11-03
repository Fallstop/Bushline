package nz.bushline.app.library

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.map.LayerFiles
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.UserLayer
import java.io.File
import java.util.UUID

/**
 * Pins a picked image (a scanned map, a track notice photo) over four corners on the map. The
 * bytes are copied into app storage first, so the layer survives the original being moved.
 */
object ImagePin {
    private const val MAX_BYTES = 40L * 1024 * 1024

    suspend fun pin(context: Context, uri: Uri, name: String, corners: List<LatLon>): UserLayer? = withContext(Dispatchers.IO) {
        require(corners.size == 4)
        val id = UUID.randomUUID().toString()
        val file = File(LayerFiles.dir(context).apply { mkdirs() }, "$id.img")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n; check(total <= MAX_BYTES) { "Image too large" }
                        out.write(buf, 0, n)
                    }
                }
            } != null
        }.getOrDefault(false)
        if (!ok) { file.delete(); return@withContext null }
        UserLayer(id, name.ifBlank { "Pinned image" }, UserLayer.Kind.IMAGE, file = file.name, corners = corners.map(Pt::of), opacity = 0.75f)
    }
}
