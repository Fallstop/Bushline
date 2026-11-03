package nz.bushline.app.gpx

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nz.bushline.app.MainActivity

/**
 * Receives GPX from other apps ("Open with", "Share"). It runs in the sender's task, reads the
 * files while it holds their grant, then hands the import to Bushline's own task, which is
 * brought forward if it is already running and started if not.
 */
class GpxReceiverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return finish()
        val uris = uris(intent)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { uris.isEmpty() && it.trimStart().startsWith("<") }
        if (uris.isEmpty() && text == null) return finish()
        val id = GpxInbox.begin()
        lifecycleScope.launch {
            // This activity has no window of its own; a slow provider would otherwise look like nothing happened.
            val note = launch { delay(400); Toast.makeText(this@GpxReceiverActivity, "Reading GPX for Bushline…", Toast.LENGTH_SHORT).show() }
            GpxInbox.read(this@GpxReceiverActivity, id, uris, text)
            note.cancel()
            startActivity(Intent(this@GpxReceiverActivity, MainActivity::class.java)
                .setAction(GpxInbox.ACTION_OPEN).putExtra(GpxInbox.EXTRA_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    private fun uris(i: Intent): List<Uri> {
        val found = when (i.action) {
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        val clip = i.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
        return (found + clip).distinct()
    }
}
