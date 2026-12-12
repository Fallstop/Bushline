package nz.bushline.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import java.io.File

/** Hands points and lines to other apps through Android's own share sheet and clipboard. */
object Sharing {
    fun text(context: Context, subject: String, text: String) = launch(context, Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    })

    internal fun sendFile(context: Context, title: String, file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".share", file)
        launch(context, Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(title, uri)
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
}

/** A page owns at most one export. Leaving it cancels a pending chooser. */
class GpxShare(private val context: Context, private val scope: CoroutineScope) {
    private var job: Job? = null

    fun route(route: SavedRoute) = prepare(route.name) { out ->
        val full = if (route.archive == null) route else (context.applicationContext as nz.bushline.app.BushlineApplication).graph.library.open(route)
        Exchange.writeRoute(full, out)
    }
    fun walk(walk: RecordingSummary) = prepare(walk.title) { out ->
        val full = if (walk.index == null) walk else (context.applicationContext as nz.bushline.app.BushlineApplication).graph.library.open(walk)
        Exchange.writeRecording(full, out)
    }
    fun place(place: nz.bushline.shared.plan.SavedPlace) = prepare(place.name) { it.append(Exchange.placeGpx(place)) }

    private fun prepare(title: String, emit: (Appendable) -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { GpxFiles(File(context.cacheDir, "share")).write(title, emit = emit) }
                Sharing.sendFile(context, title, file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn’t share this GPX. Check free space and try again.", Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
fun rememberGpxShare(): GpxShare {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { GpxShare(context, scope) }
}
