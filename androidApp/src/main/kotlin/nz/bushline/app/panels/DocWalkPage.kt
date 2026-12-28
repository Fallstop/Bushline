package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.library.RouteSave
import nz.bushline.app.share.Sharing
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanDraft
import nz.bushline.app.shell.PlanMath
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.tracksOf
import nz.bushline.app.shell.walkLine
import nz.bushline.app.shell.walksOn
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.tracking.SavedLine
import nz.bushline.app.watch.WatchShow
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.format.Units
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.tracking.SessionState

/** A walk from DOC's guide: where it goes, what DOC says about it, and the DOC tracks and huts there. */
@Composable
fun ColumnScope.DocWalkPage(id: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val guide = live.guide
    val ref = guide?.ref(id) ?: return Header("Not in this phone's DOC guide", null, nav)
    val at = ref.at ?: return Header(ref.name, null, nav, kicker = "DOC walk")
    val read by rememberGuideEntry(guide, id)
    val entry = read.entry
    val lines by key(ref, guide.revision) {
        produceState<List<List<LatLon>>?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { guide.line(id).filter { it.size >= 2 } }.getOrDefault(emptyList()) }
        }
    }
    val parts = lines.orEmpty()
    val context = LocalContext.current
    val plan = {
        actions.update { it.startPlan(PlanDraft()) }
        actions.addPoint(at, ref.name, false)
    }
    val share = {
        Sharing.text(context, ref.name, entry?.url?.let { "${ref.name}\n$it" } ?: Exchange.placeText(ref.name, at))
    }
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    PeekArea {
        Header(ref.name, listOfNotNull(ref.time, fromYou(live, at)).joinToString(" · ").ifEmpty { null }, nav,
            kicker = listOfNotNull("DOC walk", ref.difficulty).joinToString(" · "))
        GuideAlertsFor(guide, id, entry?.url, compact = actions)
        ActionRow {
            if (ref.bounds != null && (lines == null || parts.isNotEmpty())) {
                SavedFollowButton(state, actions, live, busy || parts.isEmpty()) { near ->
                    SavedLine.guide(id, guide.revision, ref.name, parts, near)
                }
                SaveGuideWalk(ref, parts, actions, live)
                RoundIcon(Icons.Frame, "Show on map", { showWalk(ref, actions) })
                MoreMenu(ref.name, showOnWatch(live, actions) { WatchShow.Wish.of(ref) } + listOf(
                    MenuChoice("Plan from here", Icons.Route, plan),
                    MenuChoice("Plan to pin", Icons.Pin) { actions.update { it.open(Route.PlanTo(at, ref.name)) } },
                    MenuChoice("Share walk", Icons.Share, share),
                ), plain = false)
            } else {
                ActionButton("Show on map", Icons.Map, primary = true, onClick = { showWalk(ref, actions) })
                ActionButton("Plan from here", Icons.Route, onClick = plan)
                RoundIcon(Icons.Share, "Share ${ref.name}", share)
            }
        }
        if (parts.isNotEmpty() && busy) Note("End the walk you're recording to follow this.")
    }
    if (read == GuideRead.Loading || lines == null) return
    if (parts.size > 1) Note("DOC maps this walk in ${parts.size} pieces. They may branch or have gaps. Choose one to follow.")
    if (parts.isEmpty() && ref.bounds != null) Note("Couldn't read the walk line. You can still plan from the pin.")
    if (ref.bounds != null) TripDownload(ref.name, ref.bounds, actions) { parts } else TripDownload(ref.name, at, actions)
    if (entry != null) {
        nz.bushline.app.photos.PhotoStrip(entry.photos)
        Intro(entry.intro)
        DetailRows(walkFacts(entry))
    }
    if (parts.isNotEmpty()) ElevationSection(parts, SourceKind.DOCUMENTED_GEOMETRY)
    LineStops(parts, doc, actions, live.guide, fallback = at)
    TracksHere(ref, parts, doc, actions)
    if (entry != null) {
        GuideSections(entry)
        DocLink(entry.url)
    }
    GuideAsOf(guide)
}

@Composable
private fun SaveGuideWalk(ref: GuideRef, parts: List<List<LatLon>>, actions: ShellActions, live: LiveUi) {
    val scope = rememberCoroutineScope()
    var writing by remember(ref.id) { mutableStateOf(false) }
    var failed by remember(ref.id) { mutableStateOf(false) }
    val saved = remember(live.yours.routes, ref.id) { live.yours.routes.lastOrNull { it.guideId == ref.id } }
    val label = when {
        saved != null -> "Saved"
        writing -> "Saving…"
        failed -> "Retry save"
        else -> "Save route"
    }
    ActionButton(label, if (saved == null) Icons.Library else Icons.Check, enabled = !writing && parts.isNotEmpty(), onClick = {
        if (saved != null) actions.update { it.open(Route.SavedRoute(saved.id), linked = true) }
        else if (!writing) {
            writing = true
            scope.launch {
                val route = withContext(Dispatchers.Default) { PlanMath.guideRoute(ref, parts) }
                actions.live.yours.saveRoute(route, null) { result ->
                    writing = false
                    failed = result != RouteSave.SAVED
                    if (!failed) actions.update {
                        if (it.route == Route.DocWalk(ref.id)) it.open(Route.SavedRoute(route.id), linked = true) else it
                    }
                }
            }
        }
    })
}

/** The whole walk when the guide has its line, else its start. */
fun showWalk(ref: GuideRef, actions: ShellActions) {
    val box = ref.bounds
    if (box != null) actions.frame(box) else ref.at?.let { actions.command(MapCommand.CenterOn(it.lat, it.lon, 14.0)) }
}

/** Distance, dogs, wheelchair access and mountain biking, as DOC gives them; the header has difficulty and time. */
fun walkFacts(e: GuideEntry): List<Pair<String, String>> = listOfNotNull(
    (e.distance ?: e.detail("Distance").joinToString(" ").ifBlank { null })?.let { "Distance" to it },
    (e.dogs ?: e.detail("Dog access").joinToString(" ").ifBlank { null })?.let { "Dogs" to it },
    ("Wheelchairs and buggies" to "Suitable").takeIf { e.wheelchairs },
    listOfNotNull(e.mtbTime, e.mtbDifficulty).joinToString(" · ").ifEmpty { null }?.let { "Mountain biking" to it },
)

/** DOC tracks the walk follows, in walking order, or near its start when the guide has only a point; each opens its own page. */
@Composable
private fun ColumnScope.TracksHere(ref: GuideRef, parts: List<List<LatLon>>, doc: DocSnapshot?, actions: ShellActions) {
    val tracks by produceState<List<DocTrack>>(emptyList(), ref, parts, doc) {
        value = if (doc == null) emptyList() else withContext(Dispatchers.Default) {
            doc.tracksOf(ref, parts)
        }
    }
    if (tracks.isEmpty()) return
    var all by rememberSaveable(ref.id) { mutableStateOf(false) }
    // A long walk is made of many DOC track pieces; the first few say enough until more are asked for.
    val shown = if (all || tracks.size <= TRACKS_SHOWN) tracks else tracks.take(TRACKS_SHOWN)
    Section("Tracks here")
    shown.forEachIndexed { i, t ->
        ListRow(t.name, Units.distance(t.lengthMeters), null, onClick = { actions.update { it.open(Route.Track(t.id), linked = true) } },
            leading = { KindMark(DocKind.Track) }, divider = i != shown.lastIndex || shown.size < tracks.size)
    }
    if (shown.size < tracks.size) ListRow("All ${tracks.size} tracks", null, null, onClick = { all = true },
        leading = { Mark(Icons.More, Alidade.Ink) }, divider = false)
}

private const val TRACKS_SHOWN = 4

/** The track page's DOC walks: walks along this track, each opening DOC's description of it. */
@Composable
fun ColumnScope.WalksOnTrack(t: DocTrack, guide: DocGuide?, actions: ShellActions) {
    val walks by produceState<List<GuideRef>>(emptyList(), t, guide) {
        value = guide?.let { g -> withContext(Dispatchers.IO) { walksOn(g.walks, t) { w -> g.line(w.id) } } }.orEmpty()
    }
    if (walks.isEmpty()) return
    Section("DOC walks")
    walks.forEachIndexed { i, w ->
        ListRow(w.name, walkLine(w), null, onClick = { actions.update { it.open(Route.DocWalk(w.id), linked = true) }; showWalk(w, actions) },
            leading = { KindMark(DocKind.Walk) }, divider = i != walks.lastIndex)
    }
}
