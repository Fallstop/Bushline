package nz.bushline.app.panels

import androidx.compose.ui.semantics.clearAndSetSemantics

import androidx.compose.ui.platform.testTag

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.update
import nz.bushline.app.offline.REQUIRED_LAYERS
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.offline.AreaGeometry
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.offline.LayerQuote
import kotlin.math.roundToInt

/** Choosing an area: the frame on the map is the area; this page picks layers and shows the exact size. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.NewAreaPage(actions: ShellActions, nav: PageNav) {
    val offline = offlineAreas()
    val q by offline.quote.collectAsStateWithLifecycle()
    val draft by offline.draft.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val quote = q?.quote
    val name = draft?.name ?: q?.suggestedName.orEmpty()
    val plan = quote?.plan
    val confirm = {
        val quoted = q
        val ring = quoted?.ring
        if (plan != null && ring != null && quoted.problem == null && offline.confirm(name, quoted.selected, ring)) nav.back()
    }
    // The download keeps its progress in a notification; asking is optional and never blocks it.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { confirm() }
    val start = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (granted) confirm() else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    PeekArea {
        val facts = listOfNotNull(name.ifBlank { null }, quote?.size?.let { AreaGeometry.label(it) })
        Header("Download area", facts.joinToString(" · ").ifEmpty { "Move the map or drag the corners to frame it" }, nav)
        if (quote != null) FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LAYER_ORDER.mapNotNull { quote.layer(it) }.forEach { l ->
                LayerChip(l, l.id in q!!.selected, locked = l.id in REQUIRED_LAYERS) {
                    offline.draft.update { d -> d?.copy(layers = q!!.selected.let { s -> if (l.id in s) s - l.id else s + l.id }) }
                }
            }
        }
        val problem = q?.problem
        if (problem != null) Text(problem, style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 8.dp))
        else if (plan != null) ActionRow {
            ActionButton("Download ${Units.bytes(plan.downloadBytes)}", Icons.Download, primary = true, onClick = start)
            q?.freeBytes?.let { Text("of ${Units.bytes(it)} free", style = Type.small, modifier = Modifier.padding(start = 8.dp)) }
        }
        // Android slows and starts refusing writes as storage fills; say so before the download, not after.
        val left = q?.freeBytes?.let { f -> plan?.let { f - it.downloadBytes } }
        if (problem == null && left != null && left < NEARLY_FULL) Text("This leaves only ${Units.bytes(left)} free on the phone. Photos, updates and other apps need room too.",
            style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 6.dp).testTag("nearly-full"))
        else if (q?.quote == null && q?.problem == null) Text("Measuring the area…", style = Type.meta, modifier = Modifier.padding(top = 8.dp))
    }
    Section("Name")
    DraftNameField(name) { v -> offline.draft.update { it?.copy(name = v) } }
    if (quote != null) {
        Section("In this area")
        LAYER_ORDER.mapNotNull { quote.layer(it) }.forEach { Fact(layerLabel(it.id), layerFacts(it)) }
        plan?.let { p ->
            val shared = p.totalBytes - p.downloadBytes
            if (shared > 0) Note("${Units.bytes(shared)} of this is already on this phone and won't download again.")
        }
        Note("Maps download in whole tiles, so a slightly smaller frame often costs the same.")
    }
    Note("Downloads keep going with Bushline in the background and pick up where they stopped if the connection drops; after the phone restarts, open Bushline to continue. Uses mobile data when Wi-Fi is off.")
}

@Composable
private fun LayerChip(l: LayerQuote, selected: Boolean, locked: Boolean, onToggle: () -> Unit) {
    // A layer with no cells here would bring only its coarse national overview.
    val empty = l.cells == 0
    val size = when { empty -> "none here"; l.downloadBytes == 0L -> "on phone"; else -> Units.bytes(l.downloadBytes) }
    val shape = RoundedCornerShape(50)
    val on = selected && !empty
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape)
            .toggleable(on, enabled = !locked && !empty, role = Role.Checkbox) { onToggle() }
            .clearAndSetSemantics { contentDescription = "${layerLabel(l.id)}, $size" + if (locked) ", always included" else "" },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.heightIn(min = 36.dp).background(if (on) Alidade.Ink else Alidade.Tint, shape).padding(start = 10.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val ink = when { on -> Alidade.Paper; empty -> Alidade.Ink3; else -> Alidade.Ink }
            if (!empty) Icon(if (on) Icons.Check else Icons.Plus, null, tint = ink, modifier = Modifier.size(15.dp))
            Text(layerLabel(l.id), style = Type.label.copy(color = ink, fontSize = 13.sp), modifier = Modifier.padding(start = 5.dp))
            Text(size, style = Type.number.copy(color = if (on) Alidade.Paper.copy(alpha = 0.78f) else Alidade.Ink3, fontSize = 13.sp),
                modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/** Plain facts from the release metadata: true survey resolution and dates, never the zoom. */
fun layerFacts(l: LayerQuote): String {
    val res = AreaQuotes.resolution(l.sources)
    val years = AreaQuotes.years(l.sources)
    return when (l.id) {
        "topo50" -> if (l.cells == 0) "No Topo50 here" else "LINZ 1:50,000 maps" + sheetNames(l).let { if (it.isEmpty()) "" else " · $it" }
        "aerial" -> if (l.cells == 0) "No aerial imagery here yet; satellite fills in" else
            listOfNotNull(coverage(l.coverage), res, years).joinToString(" · ")
        "satellite" -> listOfNotNull(res, years, "fills gaps in aerial").joinToString(" · ")
        "elevation" -> if (l.cells == 0) "No elevation data here" else listOfNotNull("Hillshade and profiles", res?.let { "$it source" }, years).joinToString(" · ")
        "osm" -> "Roads, paths and place names · always included"
        else -> l.name
    }
}

private fun sheetNames(l: LayerQuote) = l.sources.map { it.title.substringAfter(" - ", it.title) }.distinct().take(3).joinToString(", ")

private fun coverage(f: Double): String {
    val pct = (f * 100).roundToInt()
    return when { pct >= 100 -> "covers up to all of the area"; pct < 1 -> "covers under 1% of the area"; else -> "covers up to $pct% of the area" }
}

@Composable
private fun DraftNameField(value: String, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, onChange, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            decorationBox = CenteredField, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Area name" })
    }
}

private const val NEARLY_FULL = 1_000_000_000L
