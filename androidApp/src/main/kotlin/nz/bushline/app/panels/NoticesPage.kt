package nz.bushline.app.panels

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.R
import nz.bushline.app.notices.NoticeLibrary
import nz.bushline.app.notices.Notices
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** Licences of the open-source code and fonts shipped in this build. Data sources are on the credits page. */
@Composable
fun ColumnScope.NoticesPage(nav: PageNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val notices by produceState<Result<Notices>?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { Notices.parse(resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() }) }
        }
    }
    val n = notices?.getOrNull()
    PeekArea { Header("Open-source notices", n?.let { "${it.libraries.size} libraries and their licences" }, nav) }
    when {
        notices == null -> return
        n == null -> { Note("The notices could not be read from this build."); return }
    }
    Note("Bushline is built with this open-source software, used under the licences shown.")
    n.byLicence().forEach { (licence, libs) ->
        Section("${licence.name} · ${libs.size}")
        libs.forEach { LibraryRow(it) }
        if (licence.text.isNotEmpty()) Expandable("${licence.name}, full text") { licence.text }
    }
    Section("Inside the map renderer")
    Note("MapLibre Native bundles further open-source components in its native library, listed in its own notices.")
    Expandable("MapLibre Native notices") { context.asset("notices/maplibre-native-android.md") }
    Section("Fonts")
    Expandable("Noto Sans · SIL Open Font License 1.1") { "Map labels are set in Noto Sans.\n\n" + context.asset("glyphs/OFL.txt") }
}

private fun Context.asset(path: String) = assets.open(path).bufferedReader().use { it.readText() }

@Composable
private fun LibraryRow(lib: NoticeLibrary) {
    Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 6.dp)) {
        Text(lib.name, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(lib.id, lib.version).filter { it.isNotEmpty() }.joinToString(" · "), style = Type.small,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider(color = Alidade.Line2)
}

/** A row that shows long text below it on tap; the text is only read once it is opened. */
@Composable
private fun Expandable(title: String, text: suspend () -> String) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "Shown" else "Hidden" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.label, modifier = Modifier.weight(1f))
        Icon(Icons.Chevron, null, tint = Alidade.Ink3, modifier = Modifier.size(18.dp).rotate(if (open) 0f else 180f))
    }
    if (open) {
        val body by produceState<String?>(null, title) { value = withContext(Dispatchers.IO) { runCatching { text() }.getOrNull() } }
        Text(body ?: "", style = Type.mono, modifier = Modifier.padding(bottom = 12.dp))
    }
    HorizontalDivider(color = Alidade.Line2)
}
