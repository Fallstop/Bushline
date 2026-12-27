package nz.bushline.app.panels

import androidx.compose.ui.semantics.clearAndSetSemantics

import androidx.compose.ui.platform.testTag

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.BushlineApplication
import kotlinx.coroutines.flow.update
import nz.bushline.app.offline.REQUIRED_LAYERS
import nz.bushline.app.offline.rectangleMode
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.CameraReadout
import nz.bushline.shared.offline.DrawnBoundary
import nz.bushline.shared.tileapi.Point
import nz.bushline.app.offline.OfflineAreas
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.Route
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
fun ColumnScope.NewAreaPage(actions: ShellActions, nav: PageNav, camera: CameraReadout? = null) {
    val offline = offlineAreas()
    val q by offline.quote.collectAsStateWithLifecycle()
    val draft by offline.draft.collectAsStateWithLifecycle()
    val drawing = draft?.drawing
    if (drawing != null && draft?.editing == true) {
        BoundaryActions(drawing, offline, nav, camera)
        return
    }
    val ui by offline.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val graph = (context.applicationContext as BushlineApplication).graph
    val network by graph.network.coverage.collectAsStateWithLifecycle()
    val unmeteredOnly by offline.unmeteredOnly.collectAsStateWithLifecycle()
    val connection by graph.tiles.net.collectAsStateWithLifecycle()
    val queue = unmeteredOnly && !connection.unmetered
    val routingBytes = if (network.ready || network.downloading) 0 else network.total
    val trip = draft?.trip
    val current = q?.matches(draft) == true
    val quote = q?.quote
    val selected = draft?.layers ?: q?.selected.orEmpty()
    val checking = !current && quote != null
    val streets = quote?.layer("osm")
    val name = draft?.name ?: q?.suggestedName.orEmpty()
    val plan = quote?.plan?.takeIf { current }
    val same = if (current) ui.areas.firstOrNull {
        it.record.ring == draft?.ring && it.record.layers == q?.selected && (it.installed != null || it.job != null)
    } else null
    val downloadBytes = q?.downloadBytes ?: 0
    val confirm = {
        val quoted = q
        if (plan != null && quoted != null && offline.confirm(name, quoted)) {
            actions.update { it.back().open(Route.Offline) }
        }
    }
    // The download keeps its progress in a notification; asking is optional and never blocks it.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { confirm() }
    val start = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (granted || downloadBytes == 0L) confirm() else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    PeekArea {
        val dimensions = remember(draft?.ring) { draft?.ring?.let { AreaGeometry.label(AreaGeometry.size(it)) } }
        val facts = listOfNotNull(name.ifBlank { null }, dimensions)
        val title = if (trip != null) "Download map" else "Download an area"
        val meta = facts.joinToString(" · ").ifEmpty {
            if (drawing == null) "Move the map or drag the corners to frame it" else "${drawing.points.size} corners"
        }
        if (trip != null) Header(title, meta, nav)
        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Header(title, meta, nav) }
            ActionButton(if (drawing == null) "Draw" else "Edit", Icons.Edit, onClick = {
                offline.draft.update { it?.draw() }
                actions.update { it.copy(detent = Detent.Peek) }
            }, modifier = Modifier.testTag("draw-area"))
        }
        if (trip != null && draft?.outline != null) {
            InlineChoices(listOf(false, true), draft?.ring != draft?.outline,
                { if (it) "Rectangle" else "Around route" }, Modifier.testTag("trip-shape")) { rectangle ->
                offline.draft.update { it?.rectangleMode(rectangle) }
            }
        }
        if (quote != null) {
            val options = LAYER_ORDER.filterNot { it in REQUIRED_LAYERS }.mapNotNull { quote.layer(it) }
            Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // Fixed columns keep a changing byte count from moving the
                // frame and starting a second quote for a different area.
                for (pair in options.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pair.forEach { l ->
                        LayerChip(l, l.id in selected, checking = checking, modifier = Modifier.weight(1f)) {
                            offline.draft.update { d -> d?.copy(layers = (d.layers ?: selected).let { s -> if (l.id in s) s - l.id else s + l.id }) }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        // Notes come and go with each quote. Keep their room while a new size is checked, or the sheet
        // and everything riding on it would jump on every move of the map.
        val density = LocalDensity.current
        var settledPx by remember { mutableIntStateOf(0) }
        val room = if (checking) with(density) { settledPx.toDp() } else 0.dp
        Column(Modifier.fillMaxWidth().heightIn(min = room).onSizeChanged { if (!checking) settledPx = it.height }) {
            val problem = q?.problem?.takeIf { current || quote == null } ?: q?.freeBytes?.takeIf {
                plan != null && downloadBytes + routingBytes > it
            }?.let { "Not enough space for the map and offline routing. Choose fewer layers or a smaller area." }
            if (ui.problem != null) {
                Note(ui.problem!!)
                ActionRow { ActionButton("Try again", null, onClick = offline::retryOpening) }
            } else if (ui.opening) Text("Checking offline maps…", style = Type.meta,
                modifier = Modifier.heightIn(min = 56.dp).padding(top = 16.dp))
            else if (same != null) ActionRow {
                ActionButton("Open area", Icons.Map, primary = true, onClick = {
                    actions.update { it.back().open(Route.Offline).open(Route.Area(same.id)) }
                })
                Text("Already saved as ${same.name}", style = Type.small, modifier = Modifier.padding(start = 8.dp))
            }
            else if (problem != null) Text(problem, style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 8.dp))
            else if (checking) ActionRow {
                ActionButton("Checking size…", Icons.Download, enabled = false, onClick = {})
                Column(Modifier.padding(start = 8.dp)) {
                    if (streets != null) Text("Includes OSM", style = Type.small)
                    q?.freeBytes?.let { Text("${Units.bytes(it)} free", style = Type.small) }
                }
            }
            else if (plan != null) ActionRow {
                // Everything here may already be on the phone from other areas: then there is nothing to download, only an area to keep.
                if (downloadBytes == 0L) {
                    ActionButton("Keep this area", Icons.Check, primary = true, onClick = start)
                    Text("Already on this phone", style = Type.small, modifier = Modifier.padding(start = 8.dp))
                } else {
                    ActionButton("${if (queue) "Queue" else "Download"} ${Units.bytes(downloadBytes)}", Icons.Download, primary = true, onClick = start)
                    Column(Modifier.padding(start = 8.dp)) {
                        if (streets != null) Text(if (streets.downloadBytes > 0L) "Includes OSM · ${Units.bytes(streets.downloadBytes)}" else "OSM on phone", style = Type.small)
                        q?.freeBytes?.let { Text("${Units.bytes(it)} free", style = Type.small) }
                    }
                }
            }
            if (plan != null && same == null && problem == null) {
                q?.let { mapReuseText(it.totalBytes, it.downloadBytes) }?.let { Note(it) }
            }
            if (queue && downloadBytes > 0 && plan != null && same == null) Note("Starts on an unmetered connection.")
            if (plan != null && same == null && !network.ready && !network.downloading) {
                Note(if (routingBytes > 0) "Plus ${Units.bytes(routingBytes)} once for offline routing across New Zealand."
                    else "Roads and tracks for offline routing download separately when available.")
            }
            // Android slows and starts refusing writes as storage fills; say so before the download, not after.
            val left = q?.freeBytes?.let { f -> plan?.let { f - downloadBytes - routingBytes } }
            if (problem == null && left != null && left < NEARLY_FULL) Text("This leaves only ${Units.bytes(left)} free on the phone. Photos, updates and other apps need room too.",
                style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 6.dp).testTag("nearly-full"))
            else if (!ui.opening && ui.problem == null && problem == null && quote == null)
                Text("Measuring the area…", style = Type.meta, modifier = Modifier.heightIn(min = 56.dp).padding(top = 16.dp))
        }
        if (trip != null) ActionRow {
            ActionButton("Adjust area", Icons.Frame, onClick = {
                offline.draft.update { it?.copy(trip = null, ring = null, outline = null) }
                actions.update { it.copy(detent = Detent.Peek) }
            })
            RoundIcon(Icons.Map, "Show download boundary", {
                actions.update { it.copy(detent = Detent.Peek) }
                actions.command(MapCommand.Frame(trip.west, trip.south, trip.east, trip.north, download = true))
            })
        }
    }
    Section("Name")
    DraftNameField(name) { v -> offline.draft.update { it?.copy(name = v) } }
    OfflineNetworks()
    if (quote != null) Disclosure("What's in this area", Modifier.testTag("area-contents")) {
        LAYER_ORDER.mapNotNull { quote.layer(it) }.forEach {
            Fact(layerLabel(it.id), layerFacts(it))
        }
        if (current && !q?.tiles.isNullOrEmpty()) Note("Keeps the detail inside your boundary at every available zoom.")
    }
}

@Composable
private fun ColumnScope.BoundaryActions(shape: DrawnBoundary, offline: OfflineAreas, nav: PageNav, camera: CameraReadout?) {
    val count = shape.points.size
    val hint = when (shape.problem) {
        DrawnBoundary.Problem.TOO_FEW -> when (count) {
            0 -> "Tap the map to add corners"
            1 -> "Add at least two more corners"
            else -> "Add at least one more corner"
        }
        DrawnBoundary.Problem.TOO_SMALL -> "Move a corner to make a larger area"
        DrawnBoundary.Problem.CROSSED -> "Edges cross. Drag a corner or undo."
        DrawnBoundary.Problem.DATELINE -> "Choose an area on one side of the date line"
        null -> "$count corners · ${AreaGeometry.label(AreaGeometry.size(shape.points))}"
    }
    PeekArea {
        Header("Draw an area", hint, nav)
        ActionRow {
            RoundIcon(Icons.Undo, "Undo corner change", {
                offline.draft.update { d -> d?.edit { it.undo() } }
            }, enabled = shape.canUndo)
            RoundIcon(Icons.Redo, "Redo corner change", {
                offline.draft.update { d -> d?.edit { it.redo() } }
            }, enabled = shape.canRedo)
            RoundIcon(Icons.Plus, "Add corner at map centre", {
                camera?.target?.let { p -> offline.draft.update { d -> d?.edit { it.add(Point(p.lon, p.lat)) } } }
            }, enabled = camera != null && !shape.full)
            ActionButton("Use area", Icons.Check, primary = true, enabled = shape.problem == null, onClick = {
                offline.draft.update { it?.finish() }
            })
        }
        Note(when {
            count == 0 -> "Add at least three corners. + places one at the map centre."
            shape.full -> "At the ${DrawnBoundary.LIMIT}-corner limit. Tap a corner to remove it."
            else -> "Drag a corner to move it. Tap it to remove it."
        })
    }
    ActionRow {
        ActionButton("Use rectangle", Icons.Frame, onClick = { offline.draft.update { it?.copy(drawing = null, ring = null) } })
    }
}

@Composable
private fun LayerChip(l: LayerQuote, selected: Boolean, checking: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val empty = l.cells == 0
    val on = selected && !empty
    val size = when {
        empty -> "None here"
        checking && selected && l.id != "topo" -> "Checking…"
        l.downloadBytes == 0L -> "On phone"
        l.id != "topo" && !selected -> "≤ ${Units.bytes(l.downloadBytes)}"
        else -> Units.bytes(l.downloadBytes)
    }
    val shape = RoundedCornerShape(15.dp)
    val ink = if (empty) Alidade.Ink3 else Alidade.Ink
    Row(modifier.heightIn(min = 54.dp).clip(shape)
        .background(if (on) Alidade.Tint else Alidade.Sheet)
        .border(if (on) 1.5.dp else 1.dp, if (on) Alidade.Ink else Alidade.Line, shape)
        .toggleable(on, enabled = !empty, role = Role.Checkbox) { onToggle() }
        .clearAndSetSemantics { contentDescription = "${layerLabel(l.id)}, ${size.replace("≤", "up to")}" }
        .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(layerLabel(l.id), style = Type.label.copy(color = ink))
            Text(size, style = Type.small)
        }
        if (!empty) Icon(if (on) Icons.Check else Icons.Plus, null, tint = if (on) ink else Alidade.Ink3, modifier = Modifier.size(17.dp))
    }
}

@Composable
private fun DraftNameField(value: String, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, onChange, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            decorationBox = CenteredField, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Area name" })
    }
}

/** Plain facts from the release metadata: true survey resolution and dates, never the zoom. */
fun layerFacts(l: LayerQuote): String {
    val res = AreaQuotes.resolution(l.sources)
    val years = AreaQuotes.years(l.sources)
    return when (l.id) {
        "topo" -> if (l.cells == 0) "No Topo here" else "1:50,000 and 1:250,000"
        "aerial" -> if (l.cells == 0) "No aerial imagery here yet; satellite fills in" else
            listOfNotNull(coverage(l.coverage), res, years).joinToString(" · ")
        "satellite" -> listOfNotNull(res, years, "fills gaps in aerial").joinToString(" · ")
        "elevation" -> if (l.cells == 0) "No heights here" else listOfNotNull("Hill shading and climbs", res?.let { "$it detail" }, years).joinToString(" · ")
        "osm" -> "Roads, paths and place names"
        else -> l.name
    }
}

private fun coverage(f: Double): String? {
    val pct = (f * 100).roundToInt()
    // Coverage is an upper bound (a cell may be partly surveyed), so only a shortfall is worth saying.
    return when { pct >= 100 -> null; pct < 1 -> "under 1% of the area"; else -> "up to $pct% of the area" }
}

private const val NEARLY_FULL = 1_000_000_000L
