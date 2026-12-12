package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.Perf
import nz.bushline.app.map.MapCamera
import nz.bushline.app.search.MapSearch
import nz.bushline.app.search.SearchHit
import nz.bushline.app.search.SearchScope
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.GeoLink
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YourKind
import nz.bushline.app.shell.chooseStart
import nz.bushline.app.shell.track
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange

/** A waypoint search is its own sheet page. Back returns to the same draft and its mode. */
@Composable
fun ColumnScope.FindPointPage(state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav, lookup: String? = null) {
    val plan = if (lookup == null) state.plan ?: return else null
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable(lookup) { mutableStateOf(lookup.orEmpty()) }
    if (plan != null) LaunchedEffect(Unit) { requester.requestFocus(); keyboard?.show() }
    PeekArea {
        Header(when { plan == null -> "Search"; plan.points.isEmpty() -> "Choose a start"; else -> "Add a point" }, null, nav)
        SearchField(query, { query = it }, onFocus = { actions.update { it.copy(detent = Detent.Full) } },
            onDone = { focus.clearFocus() }, modifier = Modifier.fillMaxWidth(), focus = requester, tag = "waypoint-search")
    }
    val centre = remember(plan?.session) { plan?.points?.lastOrNull() ?: state.camera?.target }
    SearchResults(query.trim(), centre, actions, live,
        picking = plan != null, done = { focus.clearFocus() })
}

/** A visible destination stays on the map while a start can come from the map or the sheet. */
@Composable
fun ColumnScope.PlanToPage(to: Route.PlanTo, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val focus = LocalFocusManager.current
    var query by rememberSaveable(to) { mutableStateOf("") }
    var duplicate by remember(to) { mutableStateOf(false) }
    PeekArea {
        Header("To ${to.label ?: "dropped pin"}", "Tap the map or choose a start", nav)
        SearchField(query, { query = it; duplicate = false }, onFocus = { actions.update { it.copy(detent = Detent.Full) } },
            onDone = { focus.clearFocus() }, modifier = Modifier.fillMaxWidth(), hint = "Search for a start", tag = "start-search")
        if (duplicate) Text("Choose a different start.", style = Type.small.copy(color = Alidade.MarkerInk))
    }
    SearchResults(query.trim(), to.at, actions, live, picking = true, done = { focus.clearFocus() },
        onPick = { at, name, hut ->
            if (at == to.at) duplicate = true else actions.chooseStart(to, at, name, hut)
        })
}

@Composable
fun ColumnScope.SearchResults(
    input: String, centre: LatLon?, actions: ShellActions, live: LiveUi,
    picking: Boolean = false, done: () -> Unit, onPick: ((LatLon, String?, Boolean) -> Unit)? = null,
) {
    val link = remember(input) { if ('\n' in input) GeoLink.receive(input) else GeoLink.parse(input) }
    val query = (link as? GeoLink.Search)?.text ?: input
    val coordinate = remember(input) { (link as? GeoLink.Pin)?.at ?: if (link == null && !input.contains("://")) Exchange.parse(input) else null }
    val label = (link as? GeoLink.Pin)?.label
    val from = centre ?: MapCamera.MAINLAND.center
    val nearby = query.isBlank()
    val scopes = remember(picking) { SearchScope.entries.filterNot { picking && it == SearchScope.Tracks } }
    var scope by remember(scopes) { mutableStateOf(SearchScope.All) }
    val doc = live.doc
    val guide = live.guide
    if (link is GeoLink.Doc) {
        SharedDocResult(link, live, actions, picking, done, onPick)
        return
    }
    val index = remember(doc, guide) { lazy { MapSearch(doc, guide) } }
    val catalog = live.places.takeIf { scope == SearchScope.All || scope == SearchScope.Places }
    val matches by produceState<List<SearchHit>?>(null, index, from, query, catalog, scope) {
        value = null
        if (coordinate == null) value = withContext(Dispatchers.Default) {
            Perf.span("search.find") { index.value.find(query, from, scope, catalog, picking, if (nearby) 6 else 16) }
        }
    }

    fun pick(at: LatLon, label: String? = null, hut: Boolean = false) {
        done()
        if (onPick != null) return onPick(at, label, hut)
        actions.update { it.back() }
        actions.addPoint(at, label, hut)
        actions.command(MapCommand.CenterOn(at.lat, at.lon))
    }

    if (coordinate != null) {
        Section(if (label != null) "Shared pin" else "Coordinates")
        ListRow((if (onPick != null) "From " else if (picking) "Add " else "Go to ") + (label ?: Exchange.coordinates(coordinate)),
            when {
                coordinate !in nz.bushline.shared.geo.Nztm.mapRegion -> "Outside NZ mainland map coverage"
                label != null -> Exchange.coordinates(coordinate)
                picking -> null
                else -> "Drops a pin there"
            }, null, onClick = {
                if (picking) pick(coordinate, label) else {
                    done()
                    actions.update { it.open(Route.Pin(coordinate, label = label)) }
                    actions.command(MapCommand.CenterOn(coordinate.lat, coordinate.lon))
                }
            }, leading = { Mark(Icons.Pin, Alidade.MarkerInk) }, divider = false)
        return
    }
    if (nearby && !picking) Section("Near the map centre")
    if (nearby && picking) {
        val fix = live.location.fix?.takeIf(live::isFresh)
        val waiting = live.location.wanted && live.location.access == LocationAccess.PRECISE
        val detail = when {
            fix != null -> Exchange.coordinates(fix.point)
            waiting -> "Waiting for a location fix…"
            else -> "Find your location"
        }
        ListRow("Your position", detail, null, {
            if (fix != null) pick(fix.point, "Your position")
            else { done(); actions.live.requestPosition() }
        }, leading = { Mark(Icons.Locate, Alidade.Fix) })
    }
    Row(Modifier.fillMaxWidth().padding(top = if (nearby) 2.dp else 6.dp)
        .horizontalScroll(rememberScrollState()).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (option in scopes) {
            val selected = option == scope
            Row(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).selectable(selected, role = Role.Tab, onClick = { scope = option })
                .testTag("search-${option.name}"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center) {
                Text(option.label, style = Type.label.copy(color = if (selected) Alidade.MarkerInk else Alidade.Ink2),
                    modifier = Modifier.background(if (selected) Alidade.MarkerTint else Alidade.Sheet, ButtonShape)
                        .padding(horizontal = 11.dp, vertical = 8.dp))
            }
        }
    }
    val items = if (scope == SearchScope.All && (!nearby || picking)) {
        rememberYourItems(live, if (picking) YourKind.Places else null)
    } else emptyList()
    val saved = if (items == null) null else libraryResult(items.size > LARGE_LIBRARY, items, query, centre) {
        matchingItems(items, query, centre)
    }
    val mine = saved.orEmpty()
    if (mine.isNotEmpty()) {
        Section(if (picking) "Saved places" else "Yours")
        mine.forEachIndexed { i, item ->
            ListRow(item.title, item.detail, item.figure, {
                if (picking) item.point?.let { pick(it, item.title) } else {
                    done(); actions.update { it.open(item.route) }; item.frame(actions)
                }
            }, leading = { Mark(item.icon, item.ink) }, divider = i != mine.lastIndex)
        }
    }
    val hits = matches ?: return
    if (hits.isNotEmpty() && mine.isNotEmpty()) Section(if (nearby) "Nearby" else "On the map")
    hits.forEachIndexed { i, hit ->
        val place = hit.place
        val kind = hit.kind
        val detail = if (place != null) listOfNotNull(place.kind, if (hit.at !in nz.bushline.shared.geo.Nztm.mapRegion) "Outside map" else place.matchedAlias?.let { "Also $it" })
            else listOfNotNull(if (hit.closed) "Closed" else null, kind?.label, hit.detail)
        val subtitle = detail.joinToString(" · ")
        val figure = if (hit.distance < 5) "Here" else "${Units.distance(hit.distance)} ${Geodesy.cardinal(Geodesy.bearing(from, hit.at))}"
        ListRow(hit.name, subtitle, figure, {
            if (picking) pick(hit.at, hit.name, kind == DocKind.Hut || kind == DocKind.Campsite)
            else { done(); showResult(hit, actions, live) }
        }, leading = {
            if (kind != null) KindMark(kind, hit.id?.let { live.guide?.alerts(it)?.alerts?.size } ?: 0) else Mark(Icons.Pin, Alidade.MarkerInk)
        }, divider = i != hits.lastIndex)
    }
    if (hits.isEmpty() && saved != null && mine.isEmpty()) {
        val words = when {
            live.loadingPlaces && (scope == SearchScope.All || scope == SearchScope.Places) -> "Loading place names…"
            live.places == null && scope == SearchScope.Places -> "Place names aren’t on this phone yet. Connect to download them."
            live.doc == null && scope != SearchScope.Places -> docMissing(live.doc) ?: "Loading tracks and huts…"
            scope != SearchScope.All -> "No matches in ${scope.label.lowercase()}. Try All."
            nearby -> "No nearby places on this map."
            live.places == null -> "No matches in your Library or DOC. Connect to download NZ place names."
            else -> "No matches for “${query.take(60)}”. Try a shorter name or paste coordinates."
        }
        Text(words, style = Type.meta, modifier = Modifier.padding(vertical = 14.dp))
    }
}

internal fun showResult(hit: SearchHit, actions: ShellActions, live: LiveUi) {
    val at = hit.at
    val id = hit.id
    when {
        hit.place != null -> {
            actions.update { it.open(Route.Pin(at, hit.place)) }
            val zoom = when (hit.place.shape) { "polygon" -> 11.0; "line" -> 12.0; else -> 14.0 }
            actions.command(MapCommand.CenterOn(at.lat, at.lon, zoom))
        }
        id == null -> return
        hit.kind == DocKind.Track -> {
            actions.update { it.selectTrack(id) }
            live.doc?.track(id)?.bounds?.let(actions.frame)
        }
        hit.kind == DocKind.Walk -> {
            actions.update { it.open(Route.DocWalk(id)) }
            live.guide?.ref(id)?.let { showWalk(it, actions) }
        }
        else -> {
            actions.update { it.selectHut(id) }
            actions.command(MapCommand.CenterOn(at.lat, at.lon))
        }
    }
}
