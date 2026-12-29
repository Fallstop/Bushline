package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.BuildConfig
import nz.bushline.app.BushlineApplication
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.tracking.SessionState

/**
 * About Bushline: the version and its updates, then every credit the app owes, in one place. Map data comes first
 * because the credit line under the map opens this page.
 */
@Composable
fun ColumnScope.AboutPage(state: ShellState, live: LiveUi, nav: PageNav) {
    PeekArea { Header("About Bushline", "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD}) · maps for your own hikes in Aotearoa New Zealand", nav) }
    val updates = (LocalContext.current.applicationContext as BushlineApplication).graph.updates
    if (updates != null) UpdateSection(updates, walking = live.recording?.let { it.state != SessionState.STOPPED } ?: false)
    if (BuildConfig.SITE.isNotEmpty()) WebLink("Privacy policy", "${BuildConfig.SITE}/privacy")
    Part("Map data and licences")
    MapSources(state, live)
    Part("Open-source software")
    OpenSourceNotices()
}

/** A heading one step above [Section], dividing the page into its two halves. */
@Composable
private fun Part(title: String) {
    Spacer(Modifier.height(22.dp))
    HorizontalDivider(color = Alidade.Line)
    Text(title, style = Type.title.copy(fontSize = 17.sp, lineHeight = 20.sp), modifier = Modifier.padding(top = 12.dp).semantics { heading() })
}
