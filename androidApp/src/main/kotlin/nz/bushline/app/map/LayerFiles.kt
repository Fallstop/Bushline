package nz.bushline.app.map

import android.content.Context
import java.io.File

/** Images the user pinned to the map live here, copied in so the original can move or vanish. */
object LayerFiles {
    /** Touches the disk (filesDir may be created on first use): call it off the main thread. */
    fun dir(context: Context): File = File(context.filesDir, "user-layers")
}
