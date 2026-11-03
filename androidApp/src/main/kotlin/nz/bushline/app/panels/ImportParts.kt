package nz.bushline.app.panels

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.gpx.ImportDraft
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.route.ElevationProfile

/** Types the system picker offers; apps label .gpx inconsistently, so XML and binary are included. */
private val PICK_TYPES = arrayOf("application/gpx+xml", "application/x-gpx+xml", "application/xml", "text/xml", "application/octet-stream")

/**
 * Opens the system file picker and previews what was picked. [replacing] is an import page the
 * new one takes the place of, so "choose another file" doesn't stack previews.
 */
@Composable
fun rememberGpxPicker(actions: ShellActions, replacing: String? = null): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val id = GpxInbox.begin()
        replacing?.let(GpxInbox::discard)
        actions.update { s -> (if (replacing != null && s.route == Route.ImportGpx(replacing)) s.back() else s).open(Route.ImportGpx(id)) }
        GpxInbox.readLater(context, id, uris)
    }
    return { launcher.launch(PICK_TYPES) }
}

@Composable
fun ImportGpxRow(actions: ShellActions) {
    val pick = rememberGpxPicker(actions)
    NavRow(ImportIcon, "Import GPX", "Tracks, routes and waypoints from other apps", pick)
}

/** A document with an arrow coming in, drawn like the rest of the Alidade stroke icons. */
val ImportIcon: ImageVector = ImageVector.Builder("import", 24.dp, 24.dp, 24f, 24f).apply {
    listOf("M13.5 3.5H7A2.5 2.5 0 0 0 4.5 6v12A2.5 2.5 0 0 0 7 20.5h10a2.5 2.5 0 0 0 2.5-2.5V9.5l-6-6Z", "M13.5 3.5v6h6", "M12 11.5v6m0 0-2.5-2.5M12 17.5l2.5-2.5")
        .forEach { addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
}.build()

/** A thing in the file that can be kept or left: its kind, what it is, and a tick. */
@Composable
fun PickRow(
    title: String, detail: String?, figure: String?, icon: ImageVector, tint: Color, ink: Color,
    state: ToggleableState, onToggle: () -> Unit, divider: Boolean = true,
) {
    val on = state != ToggleableState.Off
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).triStateToggleable(state, role = Role.Checkbox, onClick = onToggle).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.alpha(if (on) 1f else 0.45f)) { Mark(icon, tint, ink) }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(title, style = Type.label.copy(color = if (on) Alidade.Ink else Alidade.Ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = Type.small, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        figure?.let { Text(it, style = Type.number.copy(fontSize = 15.sp, color = if (on) Alidade.Ink2 else Alidade.Ink3), modifier = Modifier.padding(end = 12.dp)) }
        Tick(state)
    }
    if (divider) HorizontalDivider(color = Alidade.Line2, modifier = Modifier.padding(start = 44.dp))
}

@Composable
private fun Tick(state: ToggleableState) {
    val off = state == ToggleableState.Off
    Box(
        Modifier.size(24.dp).background(if (off) Color.Transparent else Alidade.Ink, CircleShape)
            .then(if (off) Modifier.border(1.5.dp, Alidade.Line, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            ToggleableState.On -> Icon(nz.bushline.app.theme.Icons.Check, null, tint = Alidade.Paper, modifier = Modifier.size(15.dp))
            ToggleableState.Indeterminate -> Box(Modifier.size(width = 10.dp, height = 2.dp).background(Alidade.Paper))
            ToggleableState.Off -> Unit
        }
    }
}

fun tick(on: Boolean) = if (on) ToggleableState.On else ToggleableState.Off

/** Edits as you type, unlike [NameField], so Save always takes what is in the box. */
@Composable
fun NameInput(value: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, onChange, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            decorationBox = CenteredField, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Name" })
    }
}

/**
 * The lines and places of the import page on top, for the map's plan layer: kept lines in route
 * ink (gaps dashed), places as open rings until they are saved. Built off the main thread.
 */
@Composable
fun importPreview(route: Route): String? {
    val id = (route as? Route.ImportGpx)?.id
    val sessions by GpxInbox.sessions.collectAsStateWithLifecycle()
    val s = id?.let { sessions[it] }
    val d = s?.draft
    val c = s?.choice
    val json by produceState<String?>(null, d, c?.lines, c?.places, c?.join) {
        value = if (d == null || c == null) null else withContext(Dispatchers.Default) { previewGeoJson(d, c) }
    }
    return json.takeIf { id != null }
}

fun previewGeoJson(d: ImportDraft, c: ImportDraft.Choice): String = buildString {
    append("""{"type":"FeatureCollection","features":[""")
    var first = true
    fun sep() { if (!first) append(','); first = false }
    d.build(c, 0L) { "" }.routes.flatMap { it.legs }.forEach { leg ->
        sep()
        append("""{"type":"Feature","properties":{"mode":"${if (leg.mode == LegMode.STRAIGHT) "straight" else "follow"}"},"geometry":{"type":"LineString","coordinates":[""")
        leg.points.forEachIndexed { i, p -> if (i > 0) append(','); append('[').append(p.lon).append(',').append(p.lat).append(']') }
        append("]}}")
    }
    d.places.filter { it.index in c.places }.forEach { p ->
        sep()
        append("""{"type":"Feature","properties":{"n":"","role":"via"},"geometry":{"type":"Point","coordinates":[${p.point.at.lon},${p.point.at.lat}]}}""")
    }
    append("]}")
}

/** A route's profile when every point carries a height, which only an imported file can give. */
@Composable
fun RouteElevation(r: SavedRoute) {
    Section("Elevation")
    val profile = remember(r.legs) { ElevationProfile.from(r.line) }
    if (profile == null) return Text("Not available yet: elevation data isn't in this map.", style = Type.meta)
    ProfileChart(profile)
    Text("Climb ${Units.number(profile.ascent)} m · descent ${Units.number(profile.descent)} m · heights from the imported file", style = Type.meta)
}

@Composable
fun ImportedFacts(r: SavedRoute) {
    val from = r.imported ?: return
    Section("Imported")
    Fact("File", from.file ?: "Not named")
    from.creator?.let { Fact("Made with", it) }
    val times = remember(r.legs) { r.legs.filter { it.mode == LegMode.IMPORTED }.flatMap { l -> l.points.mapNotNull { it.t } } }
    if (times.isNotEmpty()) Fact("Recorded", ImportText.recorded(times.min(), times.max()))
    Fact("Imported", Formats.time(from.importedMillis))
}
