package nz.bushline.app.sample

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.BushlineApplication
import nz.bushline.app.map.LayerFiles
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.PlanMath
import java.io.File

/**
 * Seeds or clears the sample library in a debug build (docs/library-ia.md):
 *   adb shell am broadcast -n nz.bushline.app/.sample.SampleLibraryReceiver
 *   adb shell am broadcast -n nz.bushline.app/.sample.SampleLibraryReceiver --ez clear true
 * Guarded by DUMP, which the shell holds and ordinary apps cannot get.
 */
class SampleLibraryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as BushlineApplication
        val clear = intent.getBooleanExtra("clear", false)
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val graph = app.graph
                val recordings = File(app.noBackupFilesDir, "recordings")
                val images = LayerFiles.dir(app).apply { mkdirs() }
                SampleLibrary.clearWalks(recordings)
                File(images, SampleLibrary.PREFIX + "board.png").delete()
                if (clear) {
                    graph.library.update { SampleLibrary.clear(it) }.join()
                } else {
                    // Routes follow DOC tracks when the national data is loaded; it is read at launch.
                    val doc = withTimeoutOrNull(20_000) { graph.doc.filterNotNull().first() }
                    val lines = PlanMath.graph(doc)
                    val now = System.currentTimeMillis()
                    val routes = SampleLibrary.routes(lines, now) { at, within -> PlanLegs.candidates(lines, at, within) }
                    val board = runCatching { signBoard(File(images, SampleLibrary.PREFIX + "board.png")) }.getOrNull()
                    graph.library.update { SampleLibrary.merge(it, routes, SampleLibrary.places(now), SampleLibrary.layers(board)) }.join()
                    SampleLibrary.writeWalks(recordings, routes, now)
                    Log.i(TAG, "Seeded ${routes.size} sample routes (DOC data ${if (doc == null) "not loaded, legs straight" else "loaded"})")
                }
                graph.library.rescanWalks().join()
            } catch (e: Exception) {
                Log.e(TAG, "Sample library failed", e)
            } finally {
                result.finish()
            }
        }
    }

    /** A plain drawn board, so the sample image layer needs no picture from anywhere. */
    private fun signBoard(file: File): String {
        val bmp = Bitmap.createBitmap(640, 440, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFFFAF9F7.toInt())
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A211B.toInt(); style = Paint.Style.STROKE; strokeWidth = 10f }
        c.drawRect(5f, 5f, 635f, 435f, ink)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB5432A.toInt(); textSize = 64f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        c.drawText("SAMPLE LAYER", 320f, 200f, text)
        text.apply { color = 0xFF2A211B.toInt(); textSize = 34f; typeface = Typeface.DEFAULT }
        c.drawText("Bushline debug data", 320f, 260f, text)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return file.name
    }

    private companion object { const val TAG = "BushlineSample" }
}
