package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.share.Sharing
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.tracksOf
import nz.bushline.app.shell.walkLine
import nz.bushline.app.shell.walksOn
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.format.Units
import nz.bushline.shared.plan.Exchange

/** A walk from DOC's guide: where it goes, what DOC says about it, and the DOC tracks and huts there. */
@Composable
fun ColumnScope.DocWalkPage(id: String, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val guide = live.guide
    val ref = guide?.ref(id) ?: return Header("Not in this phone's DOC guide", null, nav)
    val at = ref.at ?: return Header(ref.name, null, nav, kicker = "DOC walk")
    val read by rememberGuideEntry(guide, id)
    val entry = read.entry
    val context = LocalContext.current
    PeekArea {
        Header(ref.name, listOfNotNull(ref.time, fromYou(live, at)).joinToString(" · ").ifEmpty { null }, nav,
            kicker = listOfNotNull("DOC walk", ref.difficulty).joinToString(" · "))
        ActionRow {
            ActionButton("Show on map", Icons.Map, primary = true, onClick = { showWalk(ref, actions) })
            ActionButton("Plan from here", Icons.Route, onClick = { actions.update { it.startPlan(nz.bushline.app.shell.PlanDraft(points = listOf(at))) } })
            RoundIcon(Icons.Share, "Share ${ref.name}", {
                Sharing.text(context, ref.name, entry?.url?.let { "${ref.name}\n$it" } ?: Exchange.placeText(ref.name, at))
            })
        }
    }
    if (read == GuideRead.Loading) return
    // A record that could not be read still leaves the walk's alerts, its tracks and what is near it.
    if (entry != null) GuideBody(entry, guide, walkFacts(entry), emptyList()) else GuideAlertsFor(guide, id, null)
    TracksHere(ref, guide, doc, actions)
    NearbyList(at, doc, actions, points = true, title = "Nearby huts and campsites")
    GuideAsOf(guide)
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
private fun ColumnScope.TracksHere(ref: GuideRef, guide: DocGuide, doc: DocSnapshot?, actions: ShellActions) {
    val tracks by produceState<List<DocTrack>>(emptyList(), ref, guide, doc) {
        value = if (doc == null) emptyList() else withContext(Dispatchers.Default) {
            doc.tracksOf(ref, if (ref.bounds != null) withContext(Dispatchers.IO) { guide.line(ref.id) } else emptyList())
        }
    }
    if (tracks.isEmpty()) return
    var all by rememberSaveable(ref.id) { mutableStateOf(false) }
    // A long walk is made of many DOC track pieces; the first few say enough until more are asked for.
    val shown = if (all || tracks.size <= TRACKS_SHOWN) tracks else tracks.take(TRACKS_SHOWN)
    Section("Tracks here")
    shown.forEachIndexed { i, t ->
        ListRow(t.name, Units.distance(t.lengthMeters), null, onClick = { actions.update { it.selectTrack(t.id) } },
            leading = { KindMark(DocKind.Track) }, divider = i != shown.lastIndex || shown.size < tracks.size)
    }
    if (shown.size < tracks.size) ListRow("All ${tracks.size} tracks", null, null, onClick = { all = true },
        leading = { Mark(Icons.More, Alidade.Tint, Alidade.Ink) }, divider = false)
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
        ListRow(w.name, walkLine(w), null, onClick = { actions.update { it.open(Route.DocWalk(w.id)) }; showWalk(w, actions) },
            leading = { KindMark(DocKind.Walk) }, divider = i != walks.lastIndex)
    }
}
