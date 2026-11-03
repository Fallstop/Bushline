package nz.bushline.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Hands points and lines to other apps through Android's own share sheet and clipboard. */
object Sharing {
    fun text(context: Context, subject: String, text: String) = launch(context, Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    })

    /** Writes [content] to a fresh file in the share cache, so an old export is never sent by mistake. */
    fun gpx(context: Context, title: String, content: String) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, safeName(title) + ".gpx").apply { writeText(content) }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".share", file)
        launch(context, Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, exclude = arrayOf(android.content.ComponentName(context, nz.bushline.app.gpx.GpxReceiverActivity::class.java)))
    }

    fun copy(context: Context, label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /** [exclude] keeps Bushline's own GPX import out of its export's share sheet. */
    private fun launch(context: Context, intent: Intent, exclude: Array<android.content.ComponentName> = emptyArray()) =
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { if (exclude.isNotEmpty()) putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, exclude) })

    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().take(60).ifEmpty { "bushline" }
}
