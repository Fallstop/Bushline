package nz.bushline.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.shell.BushlineScreen
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.app.theme.AlidadeTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { AlidadeTheme { BushlineScreen(viewModel) } }
        // A recreated activity has already shown its import; the intent is only acted on once.
        if (savedInstanceState == null) openImport(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openImport(intent)
    }

    private fun openImport(intent: Intent?) {
        GpxInbox.idFrom(intent)?.let { id -> viewModel.update { it.open(Route.ImportGpx(id)) } }
    }
}
