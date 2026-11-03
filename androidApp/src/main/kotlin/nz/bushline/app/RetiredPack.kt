package nz.bushline.app

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import java.io.File

/**
 * Removes what the retired Anchorage demo pack left on phones that ran an earlier build: its
 * download store, the verified fixture and imagery copies, and the saved choice of map source.
 */
object RetiredPack {
    fun clean(context: Context) {
        val left = listOf(File(context.noBackupFilesDir, "pack-store"), File(context.filesDir, "packs"), File(context.filesDir, "imagery"))
            .filter { it.exists() }
        left.forEach { dir -> if (!dir.deleteRecursively()) Log.w("RetiredPack", "Could not remove ${dir.name}") }
        val prefs = context.getSharedPreferences("map", Context.MODE_PRIVATE)
        if (prefs.contains("source")) prefs.edit { remove("source") }
    }
}
