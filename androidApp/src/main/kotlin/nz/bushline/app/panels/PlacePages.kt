package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.shared.search.Gazetteer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.near
import nz.bushline.app.shell.Confirm
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.share.Sharing
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedPlace
import java.util.UUID

/** Where a header's title starts: past the back control on a nested page, else just in from the margin. */
fun headerIndent(nav: PageNav) = if (nav.nested) 50.dp else 2.dp

@Composable
fun ColumnScope.Header(title: String, meta: String?, nav: PageNav, kicker: String? = null, action: (@Composable () -> Unit)? = null) =
    if (nav.nested) PageHeader(title, meta, onBack = nav.back, kicker = kicker, action = action)
    else PageHeader(title, meta, onClose = nav.back, closeLabel = "Close $title", kicker = kicker, action = action)

fun fromYou(live: LiveUi, p: LatLon): String? = live.location.fix?.takeIf { live.isFresh(it) }?.let { f ->
    "${Units.distance(Geodesy.distance(f.point, p))} ${Geo.compassWord(Geodesy.bearing(f.point, p))} of you"
}

/**
 * Keep it, route to it, send it or copy its coordinates. Saving
 * opens the kept place only once it is on disk; until then the point stays, with any error.
 */
@Composable
fun PointActions(name: String, at: LatLon, actions: ShellActions, hut: Boolean = false, position: Boolean = false, place: (() -> SavedPlace)?) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    ActionRow {
        if (place != null) ActionButton("Save", Icons.Pin, primary = true, onClick = {
            val p = place()
            failed = false
            actions.live.yours.savePlace(p) { ok -> if (ok) actions.update { it.open(Route.Place(p.id)) } else failed = true }
        })
        val add = actions.preview != null
        ActionButton(when { add -> "Add point"; position -> "Plan from here"; else -> "Plan to here" }, Icons.Route, onClick = {
            val label = name.takeUnless { it == "Pin" }
            if (add || position) startAt(actions, at, label, hut)
            else actions.update { it.open(Route.PlanTo(at, label, hut)) }
        })
        RoundIcon(Icons.Share, "Share $name", { Sharing.text(context, name, Exchange.placeText(name, at)) })
        RoundIcon(Icons.Copy, "Copy coordinates", { Sharing.copy(context, name, Exchange.coordinates(at)) })
    }
    if (failed) Text("Couldn't save: the phone's storage refused it.", style = Type.small.copy(color = Alidade.MarkerInk),
        modifier = Modifier.padding(top = 6.dp))
}

private fun startAt(actions: ShellActions, at: LatLon, label: String?, hut: Boolean) {
    actions.update { it.startPlan(PlanDraft()) }
    actions.addPoint(at, label, hut)
}

@Composable
fun StartHere(name: String?, at: LatLon, actions: ShellActions, hut: Boolean = false) {
    if (actions.preview == null) NavRow(Icons.Route, "Plan from here", null) { startAt(actions, at, name, hut) }
}

fun newPlace(name: String, at: LatLon) = SavedPlace(UUID.randomUUID().toString(), name, Pt.of(at), createdMillis = System.currentTimeMillis())

/** A default name from what is nearby, so a saved pin is recognisable without typing. */
fun placeName(at: LatLon, doc: DocSnapshot?, places: Gazetteer? = null): String {
    val near = doc?.near(at, 400.0, 20).orEmpty()
    near.firstOrNull { it.kind != DocKind.Track }?.let { return "Near ${it.name}" }
    near.firstOrNull { it.kind == DocKind.Track && it.distance < 150 }?.let { return "On ${it.name}" }
    places?.nearby(at, 550.0, 1)?.firstOrNull()?.let { return "Near ${it.place.name}" }
    return "Pin, ${Formats.day(System.currentTimeMillis())}"
}

@Composable
fun ColumnScope.PinPage(at: LatLon, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav,
                        place: nz.bushline.shared.search.NamedPlace? = null, label: String? = null) {
    if (place != null) {
        PeekArea {
            Header(place.name, listOfNotNull(place.kind, fromYou(live, at)).joinToString(" · "), nav)
            PointActions(place.name, at, actions) { newPlace(place.name, at) }
        }
        StartHere(place.name, at, actions)
        TripDownload(place.name, at, actions)
        if (place.shape != "point") Note("This pin marks the map label. Access may be elsewhere.")
        NearbyList(at, doc, actions)
        Coordinates(at) {
            Fact("Source", "LINZ · NZ Gazetteer")
            place.district?.let { Fact("Land district", it) }
            if (!place.official) Fact("Name status", "Unofficial")
            place.matchedAlias?.let { Fact("Also listed as", it) }
        }
        return
    }
    val name = label ?: androidx.compose.runtime.key(at) {
        produceState("Pin, ${Formats.day(System.currentTimeMillis())}", at, doc, live.places) {
            value = withContext(Dispatchers.Default) { placeName(at, doc, live.places?.index) }
        }.value
    }
    PeekArea {
        Header(label ?: "Dropped pin", listOfNotNull(name.takeIf { label == null && !it.startsWith("Pin,") }, fromYou(live, at)).joinToString(" · ")
            .ifEmpty { Exchange.coordinates(at) }, nav)
        PointActions(label ?: "Pin", at, actions) { newPlace(name, at) }
    }
    StartHere(label, at, actions)
    TripDownload(name, at, actions)
    NearbyList(at, doc, actions)
    Coordinates(at)
}

@Composable
fun ColumnScope.PlacePage(id: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val place = live.yours.places.firstOrNull { it.id == id } ?: return Header("Place removed", null, nav)
    val at = place.at.latLon
    PeekArea {
        Header(place.name, fromYou(live, at) ?: "Saved ${Formats.time(place.createdMillis)}", nav, kicker = "Your place")
        PointActions(place.name, at, actions, place = null)
    }
    if (place.note.isNotBlank()) Text(place.note, style = Type.body, modifier = Modifier.padding(top = 12.dp))
    NavRow(Icons.Edit, "Edit name and notes", null) { actions.update { it.open(Route.EditPlace(id)) } }
    StartHere(place.name, at, actions)
    TripDownload(place.name, at, actions)
    NearbyList(at, doc, actions)
    Coordinates(at)
    DeleteRow("place", state.confirm == Confirm.Delete(Route.Place(id)),
        ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.Place(id))) } },
        cancel = { actions.update { it.copy(confirm = null) } },
        delete = { actions.live.yours.deletePlace(id); actions.update { it.copy(confirm = null).back() } })
}

/** Keep both fields together, so editing one never writes an out-of-date copy of the other. */
@Composable
fun ColumnScope.EditPlacePage(id: String, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val place = live.yours.places.firstOrNull { it.id == id } ?: return Header("Place removed", null, nav)
    var name by rememberSaveable(id) { mutableStateOf(place.name) }
    var notes by rememberSaveable(id) { mutableStateOf(place.note) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var saving by remember(id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    PeekArea { Header("Edit place", Exchange.coordinates(place.at.latLon), nav) }
    Section("Name")
    NameInput(name) { if (!saving) { name = it; error = null } }
    Section("Notes")
    BasicTextField(notes, { if (!saving) { notes = it; error = null } },
        textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
        minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
            .background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { contentDescription = "Place notes" })
    Text("Notes stay on this phone unless you include them in a GPX file.", style = Type.small,
        modifier = Modifier.padding(vertical = 8.dp))
    error?.let { Text(it, style = Type.small.copy(color = Alidade.MarkerInk)) }
    ActionRow {
        ActionButton(if (saving) "Saving…" else "Save changes", Icons.Check, primary = true, onClick = {
            focus.clearFocus()
            if (name.isBlank()) error = "Give the place a name."
            else if (!saving) {
                saving = true
                actions.live.yours.savePlace(place.copy(name = name.trim(), note = notes.trim())) { ok ->
                    saving = false
                    if (ok) actions.update { if (it.route == Route.EditPlace(id)) it.back() else it }
                    else error = "Couldn't save changes. Check storage and try again."
                }
            }
        })
        if (!saving) ActionButton("Cancel", null, onClick = nav.back)
    }
}

/** Edits in place, saving once on focus loss (including the keyboard's Done action). */
@Composable
fun NameField(name: String, onRename: (String) -> Unit) {
    var text by remember(name) { mutableStateOf(name) }
    val focus = LocalFocusManager.current
    var focused by remember(name) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Paper, RoundedCornerShape(12.dp))
        .border(1.dp, Alidade.Ink.copy(alpha = 0.16f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            decorationBox = CenteredField,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Name" }.onFocusChanged {
                val commit = focused && !it.isFocused
                focused = it.isFocused
                if (commit) {
                    text = text.trim().ifEmpty { name }
                    if (text != name) onRename(text)
                }
            })
    }
}

@Composable
fun ColumnScope.DeleteRow(what: String, confirming: Boolean, ask: () -> Unit, cancel: () -> Unit, delete: () -> Unit) {
    // A name being edited saves when focus leaves; that must land before the delete, or it would bring the thing back.
    val focus = LocalFocusManager.current
    if (!confirming) return ActionRow(Modifier.padding(top = 18.dp)) { ActionButton("Delete $what", Icons.Trash, onClick = ask) }
    Text("Delete this $what from this phone?", style = Type.label, modifier = Modifier.padding(top = 18.dp))
    ActionRow {
        ActionButton("Keep", null, onClick = cancel)
        ActionButton("Delete", Icons.Trash, primary = true, onClick = { focus.clearFocus(); delete() })
    }
}
