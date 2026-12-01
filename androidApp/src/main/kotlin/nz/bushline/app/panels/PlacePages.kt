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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
fun ColumnScope.Header(title: String, meta: String?, nav: PageNav, kicker: String? = null) =
    if (nav.nested) PageHeader(title, meta, onBack = nav.back, kicker = kicker)
    else PageHeader(title, meta, onClose = nav.back, closeLabel = "Close $title", kicker = kicker)

fun fromYou(live: LiveUi, p: LatLon): String? = live.location.fix?.takeIf { live.isFresh(it) }?.let { f ->
    "${Units.distance(Geodesy.distance(f.point, p))} ${Geo.compassWord(Geodesy.bearing(f.point, p))} of you"
}

/**
 * The same four things for every point: keep it, start a route from it, send it, copy it. Saving
 * opens the kept place only once it is on disk; until then the point stays, with any error.
 */
@Composable
fun PointActions(name: String, at: LatLon, actions: ShellActions, place: (() -> SavedPlace)?) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    ActionRow {
        if (place != null) ActionButton("Save", Icons.Pin, primary = true, onClick = {
            val p = place()
            failed = false
            actions.live.yours.savePlace(p) { ok -> if (ok) actions.update { it.open(Route.Place(p.id)) } else failed = true }
        })
        ActionButton("Plan from here", Icons.Route, onClick = { actions.update { it.startPlan(PlanDraft(points = listOf(at))) } })
        RoundIcon(Icons.Share, "Share $name", { Sharing.text(context, name, Exchange.placeText(name, at)) })
        RoundIcon(Icons.Copy, "Copy coordinates", { Sharing.copy(context, name, Exchange.coordinates(at)) })
    }
    if (failed) Text("Couldn't save: the phone's storage refused it.", style = Type.small.copy(color = Alidade.MarkerInk),
        modifier = Modifier.padding(top = 6.dp))
}

fun newPlace(name: String, at: LatLon) = SavedPlace(UUID.randomUUID().toString(), name, Pt.of(at), createdMillis = System.currentTimeMillis())

/** A default name from what is nearby, so a saved pin is recognisable without typing. */
fun placeName(at: LatLon, doc: DocSnapshot?): String {
    val near = doc?.near(at, 400.0, 20).orEmpty()
    near.firstOrNull { it.kind != DocKind.Track }?.let { return "Near ${it.name}" }
    near.firstOrNull { it.kind == DocKind.Track && it.distance < 150 }?.let { return "On ${it.name}" }
    return "Pin, ${Formats.day(System.currentTimeMillis())}"
}

@Composable
fun ColumnScope.PinPage(at: LatLon, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val name = remember(at, doc) { placeName(at, doc) }
    PeekArea {
        Header("Dropped pin", listOfNotNull(name.takeIf { doc != null && !it.startsWith("Pin,") }, fromYou(live, at)).joinToString(" · ")
            .ifEmpty { Exchange.coordinates(at) }, nav)
        PointActions("Pin", at, actions) { newPlace(name, at) }
    }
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
    NearbyList(at, doc, actions)
    Coordinates(at)
    Section("Name")
    NameField(place.name) { actions.live.yours.savePlace(place.copy(name = it)) {} }
    DeleteRow("place", state.confirm == Confirm.Delete(Route.Place(id)),
        ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.Place(id))) } },
        cancel = { actions.update { it.copy(confirm = null) } },
        delete = { actions.live.yours.deletePlace(id); actions.update { it.copy(confirm = null).back() } })
}

/** Edits in place and saves when the keyboard is dismissed or focus leaves. */
@Composable
fun NameField(name: String, onRename: (String) -> Unit) {
    var text by remember(name) { mutableStateOf(name) }
    val focus = LocalFocusManager.current
    val commit = { text.trim().takeIf { it.isNotEmpty() && it != name }?.let(onRename); Unit }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Paper, RoundedCornerShape(12.dp))
        .border(1.dp, Alidade.Ink.copy(alpha = 0.16f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { commit(); focus.clearFocus() }),
            decorationBox = CenteredField,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Name" }.onFocusChanged { if (!it.isFocused) commit() })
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
