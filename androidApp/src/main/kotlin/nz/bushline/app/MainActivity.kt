package nz.bushline.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.panels.showImport
import nz.bushline.app.shell.BushlineScreen
import nz.bushline.app.shell.GeoLink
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
        // The sheet is always paper and BushlineScreen suits the status bar to the map, whatever the phone's dark mode.
        // enableEdgeToEdge sets the bars again at every change of configuration, so it is told to keep what they are.
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = true
        bars.isAppearanceLightNavigationBars = true
        enableEdgeToEdge(
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { !bars.isAppearanceLightStatusBars },
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { !bars.isAppearanceLightNavigationBars },
        )
        super.onCreate(savedInstanceState)
        Perf.mark("activity.onCreate")
        setContent { AlidadeTheme { BushlineScreen(viewModel) } }
        // A recreated activity has already shown its import; the intent is only acted on once.
        if (savedInstanceState == null) openLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLink(intent)
    }

    private fun openLink(intent: Intent?) {
        if (intent?.action == ACTION_UPDATES) return viewModel.update { if (it.route == Route.About) it else it.open(Route.About) }
        val text = intent?.action == Intent.ACTION_SEND && intent.type == "text/plain"
        if (text || intent?.action == Intent.ACTION_VIEW && intent.data?.scheme in setOf("geo", "http", "https")) {
            val link = if (text) GeoLink.receive(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
                else GeoLink.parse(intent.dataString.orEmpty())
            if (link != null) viewModel.open(link)
            else android.widget.Toast.makeText(this, "Couldn’t read this map location.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        GpxInbox.idFrom(intent)?.let { id -> viewModel.update { it.open(Route.ImportGpx(id)) } }
    }

    companion object {
        /** Opens About Bushline, where updates are. */
        const val ACTION_UPDATES = "nz.bushline.app.UPDATES"
    }
}
