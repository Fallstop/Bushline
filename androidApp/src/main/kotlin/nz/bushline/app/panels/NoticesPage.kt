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
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** Licences of the open-source code and fonts shipped in this build. */
@Composable
fun ColumnScope.OpenSourceNotices() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val notices by produceState<Result<Notices>?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { Notices.parse(resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() }) }
        }
    }
    val n = notices?.getOrNull()
    // The bundled notices below stand on their own, so they show even if the generated list can't be read.
    when {
        notices == null -> Unit
        n == null -> Note("The library list could not be read from this build.")
        else -> {
            Note("Bushline is built with ${n.libraries.size} open-source libraries, used under the licences shown. Each group opens to its full text.")
            n.byLicence().forEach { (licence, libs) ->
                Section("${licence.name} · ${libs.size}")
                libs.forEach { LibraryRow(it) }
                if (licence.text.isNotEmpty()) Expandable("${licence.name}, full text") { licence.text }
            }
        }
    }
    Section("Copyright notices")
    Note("The copyright lines the licences above require, and components bundled inside other libraries.")
    Expandable("MapLibre Native and its bundled components") { context.asset("notices/maplibre-native-android.md") }
    Expandable("MapLibre Native components its notice leaves out") { context.asset("notices/maplibre-native-components.md") }
    if (nz.bushline.app.BuildConfig.NATIVE_AVIF) {
        Expandable("Native AVIF decoder · libavif, dav1d and libyuv") {
            context.asset("notices/native-avif.md") + "\n\n" + context.asset("notices/libavif.txt") +
                "\n\n" + context.asset("notices/dav1d.txt") + "\n\n" + context.asset("notices/libyuv.txt")
        }
    }
    Expandable("Topo renderer · Blood, musl, FDLIBM and ruzstd") { context.asset("notices/topo-renderer.txt") }
    Expandable("MapLibre Android Gestures") { context.asset("notices/maplibre-gestures-android.md") }
    Expandable("Protocol Buffers (in Preferences External Protobuf)") { context.asset("notices/protobuf.txt") }
    Expandable("Public Suffix List (in okhttp) · MPL-2.0") {
        "OkHttp includes a compiled copy of the Public Suffix List, https://publicsuffix.org/list/public_suffix_list.dat, " +
            "which is subject to the Mozilla Public License 2.0. Its source is available at that address.\n\n" +
            n?.licences?.get("MPL-2.0")?.text.orEmpty()
    }
    Section("Fonts")
    Expandable("Noto Sans · SIL Open Font License 1.1") { "Map labels are set in Noto Sans.\n\n" + context.asset("glyphs/OFL.txt") }
    Expandable("Nimbus Sans · SIL Open Font License 1.1") {
        "The names on the Topo map are set in Nimbus Sans, from the URW++ Core 35 fonts, Version 2.00.\n\n" +
            context.asset("notices/nimbus-sans-ofl.txt")
    }
}

private fun Context.asset(path: String) = assets.open(path).bufferedReader().use { it.readText() }

private val MARKDOWN_LINK = Regex("""\[([^\]]*)\]\(([^)]*)\)""")

private val OWN_LINE = Regex("""^([*-] |#|\d+\.|\(\w\) |\w[\w ]{0,15}: )""")
private val RULE = Regex("""^[=_*\-\s]+$""")

/**
 * Licence files are hard-wrapped for a terminal. Each paragraph becomes one string (one Text keeps each layout
 * small): a line of 50+ characters is taken as wrapped and joined to the next, unless that starts a list item or a
 * "Label: value" line.
 * Markdown links read as "name (url)" and ruled separator lines are dropped.
 */
internal fun readable(text: String): List<String> =
    text.replace(MARKDOWN_LINK) { m -> m.groupValues[1].let { name -> if (name == m.groupValues[2]) name else "$name (${m.groupValues[2]})" } }
        .split(Regex("""\n\s*\n""")).filterNot { RULE.matches(it) }.map { para ->
            val lines = para.trim().lines()
            buildString {
                lines.forEachIndexed { i, raw ->
                    if (i > 0) append(if (lines[i - 1].length >= 50 && !OWN_LINE.containsMatchIn(raw.trim())) ' ' else '\n')
                    append(raw.trim())
                }
            }
        }.filter { it.isNotEmpty() }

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
        val body by produceState<List<String>>(emptyList(), title) {
            value = withContext(Dispatchers.IO) { runCatching { readable(text()) }.getOrDefault(listOf("This text could not be read.")) }
        }
        Column(Modifier.padding(bottom = 12.dp)) { body.forEach { Text(it, style = Type.small.copy(color = Alidade.Ink2), modifier = Modifier.padding(bottom = 8.dp)) } }
    }
    HorizontalDivider(color = Alidade.Line2)
}
