package nz.bushline.app.map

import android.content.Context
import java.io.File

/** Images the user pinned to the map live here, copied in so the original can move or vanish. */
object LayerFiles {
    fun dir(context: Context): File = File(context.filesDir, "user-layers").apply { mkdirs() }
}
