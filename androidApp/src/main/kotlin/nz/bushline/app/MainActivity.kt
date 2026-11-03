package nz.bushline.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.panels.showImport
import nz.bushline.app.shell.BushlineScreen
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.app.theme.AlidadeTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ShellViewModel by viewModels()
    private var replacingImport: String? = null

    // Registered here, not in a page, so a pick still arrives if Bushline is killed while the picker is open.
    private val gpxPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val id = GpxInbox.begin()
        val replacing = replacingImport?.also(GpxInbox::discard)
        viewModel.update { it.showImport(id, replacing) }
        GpxInbox.readLater(this, id, uris)
    }

    /** [replacing] is an import page the picked files take the place of. */
    fun pickGpx(replacing: String? = null) {
        replacingImport = replacing
        gpxPicker.launch(GpxInbox.PICK_TYPES)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Perf.mark("activity.onCreate")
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
