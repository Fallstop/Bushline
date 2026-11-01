package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import nz.bushline.app.pack.InstalledPack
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
import nz.bushline.shared.doc.Nearby
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedPlace
import java.util.UUID

@Composable
fun ColumnScope.Header(title: String, meta: String?, nav: PageNav, kicker: String? = null) =
    if (nav.nested) PageHeader(title, meta, onBack = nav.back, kicker = kicker)
    else PageHeader(title, meta, onClose = nav.back, closeLabel = "Close $title", kicker = kicker)

/** DOC records bunks as text such as "34 each"; show the count when there is one. */
fun bunkLabel(raw: String?): String? = raw?.let { r -> Regex("^\\d+").find(r.trim())?.value?.let { "$it bunks" } ?: r }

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
    if (failed) Text("Couldn't save: the device's storage refused it.", style = Type.small.copy(color = Alidade.MarkerInk),
        modifier = Modifier.padding(top = 6.dp))
}

fun newPlace(name: String, at: LatLon) = SavedPlace(UUID.randomUUID().toString(), name, Pt.of(at), createdMillis = System.currentTimeMillis())

/** A default name from what is nearby, so a saved pin is recognisable without typing. */
fun placeName(at: LatLon, pack: InstalledPack?): String {
    val hut = pack?.huts?.minByOrNull { Geodesy.distance(at, it.position) }?.takeIf { Geodesy.distance(at, it.position) < 400 }
    if (hut != null) return "Near ${hut.name}"
    val n = pack?.let { Nearby.around(at, it.tracks, emptyList(), 1).firstOrNull() }?.takeIf { it.distance < 150 }
    return n?.let { "On ${it.name}" } ?: "Pin, ${Formats.day(System.currentTimeMillis())}"
}

@Composable
fun ColumnScope.PinPage(at: LatLon, pack: InstalledPack?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    PeekArea {
        Header(grid(at), fromYou(live, at) ?: Exchange.coordinates(at), nav, kicker = "Dropped pin · NZTM")
        PointActions("Pin", at, actions) { newPlace(placeName(at, pack), at) }
    }
    Section("Location")
    Fact("Lat, lon", Units.latLon(at.lat, at.lon))
    NearbyList(at, pack, actions)
}

@Composable
fun ColumnScope.PlacePage(id: String, state: ShellState, pack: InstalledPack?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val place = live.yours.places.firstOrNull { it.id == id } ?: return Header("Place removed", null, nav)
    val at = place.at.latLon
    PeekArea {
        Header(place.name, listOfNotNull(fromYou(live, at), grid(at)).joinToString(" · "), nav, kicker = "Your place")
        PointActions(place.name, at, actions, place = null)
    }
    Section("Name")
    NameField(place.name) { actions.live.yours.savePlace(place.copy(name = it)) {} }
    Section("Location")
    Fact("Lat, lon", Units.latLon(at.lat, at.lon))
    Fact("Saved", Formats.time(place.createdMillis))
    NearbyList(at, pack, actions)
    DeleteRow("place", state.confirm == Confirm.Delete(Route.Place(id)),
        ask = { actions.update { it.copy(confirm = Confirm.Delete(Route.Place(id))) } },
        cancel = { actions.update { it.copy(confirm = null) } },
        delete = { actions.live.yours.deletePlace(id); actions.update { it.copy(confirm = null).back() } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.HutPage(id: String, pack: InstalledPack?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val hut = pack?.huts?.firstOrNull { it.id == id } ?: return Header("Hut not in this map", null, nav)
    PeekArea {
        Header(hut.name, listOfNotNull(bunkLabel(hut.bunks), fromYou(live, hut.position)).joinToString(" · ").ifEmpty { null }, nav,
            kicker = hut.kind ?: "DOC hut")
        PointActions(hut.name, hut.position, actions) { newPlace(hut.name, hut.position) }
    }
    if (hut.facilities.isNotEmpty() || hut.userStatus != null) {
        FlowRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            hut.userStatus?.let { Flag(it.lowercase().replaceFirstChar(Char::uppercase)) }
            hut.facilities.forEach { Flag(it) }
        }
    }
    Section("Location")
    Fact("NZTM", grid(hut.position))
    Fact("Lat, lon", Units.latLon(hut.position.lat, hut.position.lon))
    Note("DOC open data from when this map was made. Check DOC for bookings and alerts.")
}

@Composable
private fun ColumnScope.NearbyList(at: LatLon, pack: InstalledPack?, actions: ShellActions) {
    pack ?: return
    val near = Nearby.around(at, pack.tracks, pack.huts, limit = 3).filter { it.distance < 5_000 }
    if (near.isEmpty()) return
    Section("Nearby")
    near.forEachIndexed { i, n ->
        ListRow(n.name, null, "${Units.distance(n.distance)} ${Geo.compassWord(n.bearing)}",
            onClick = { actions.update { if (n.isHut) it.selectHut(n.id) else it.selectTrack(n.id) } },
            leading = { KindMark(n.isHut) }, divider = i != near.lastIndex)
    }
}

/** Edits in place and saves when the keyboard is dismissed or focus leaves. */
@Composable
fun NameField(name: String, onRename: (String) -> Unit) {
    var text by remember(name) { mutableStateOf(name) }
    val focus = LocalFocusManager.current
    val commit = { text.trim().takeIf { it.isNotEmpty() && it != name }?.let(onRename); Unit }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, { text = it }, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { commit(); focus.clearFocus() }),
            decorationBox = CenteredField,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Name" }.onFocusChanged { if (!it.isFocused) commit() })
    }
}

@Composable
fun ColumnScope.DeleteRow(what: String, confirming: Boolean, ask: () -> Unit, cancel: () -> Unit, delete: () -> Unit) {
    if (!confirming) return ActionRow(Modifier.padding(top = 18.dp)) { ActionButton("Delete $what", Icons.Trash, onClick = ask) }
    Text("Delete this $what from the device?", style = Type.label, modifier = Modifier.padding(top = 18.dp))
    ActionRow {
        ActionButton("Keep", null, onClick = cancel)
        ActionButton("Delete", Icons.Trash, primary = true, onClick = delete)
    }
}
