package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import nz.bushline.app.shell.tracksAt
import nz.bushline.app.shell.walkLine
import nz.bushline.app.shell.walksOn
import nz.bushline.app.theme.Icons
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.doc.GuideEntry
import nz.bushline.shared.format.Units
import nz.bushline.shared.plan.Exchange

/** A walk from DOC's guide: where it starts, what DOC says about it, and the DOC tracks and huts there. */
@Composable
fun ColumnScope.DocWalkPage(id: String, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val guide = live.guide
    val ref = guide?.ref(id) ?: return Header("Not in this phone's DOC guide", null, nav)
    val at = ref.at ?: return Header(ref.name, null, nav, kicker = "DOC walk")
    val entry by rememberGuideEntry(guide, id)
    val context = LocalContext.current
    PeekArea {
        Header(ref.name, listOfNotNull(ref.time, fromYou(live, at)).joinToString(" · ").ifEmpty { null }, nav,
            kicker = listOfNotNull("DOC walk", ref.difficulty).joinToString(" · "))
        ActionRow {
            ActionButton("Show on map", Icons.Map, primary = true, onClick = { actions.command(MapCommand.CenterOn(at.lat, at.lon, 14.0)) })
            ActionButton("Plan from here", Icons.Route, onClick = { actions.update { it.startPlan(nz.bushline.app.shell.PlanDraft(points = listOf(at))) } })
            RoundIcon(Icons.Share, "Share ${ref.name}", {
                Sharing.text(context, ref.name, entry?.url?.let { "${ref.name}\n$it" } ?: Exchange.placeText(ref.name, at))
            })
        }
    }
    val e = entry ?: return
    // The header already gives the time when DOC's walk record has one.
    GuideBody(e, guide, emptyList(), walkFacts(e).filterNot { ref.time != null && it.first == "Time" }, emptyList())
    TracksHere(at, doc, actions)
    NearbyList(at, doc, actions, points = true, title = "Nearby huts and campsites")
    GuideAsOf(guide)
}

/** Distance, time and dogs, as DOC lists them for a walk. */
fun walkFacts(e: GuideEntry): List<Pair<String, String>> = listOfNotNull(
    e.detail("Distance").joinToString(" ").ifBlank { null }?.let { "Distance" to it },
    (e.time ?: e.detail("Walking and tramping").firstOrNull())?.let { "Time" to it },
    (e.dogs ?: e.detail("Dog access").joinToString(" ").ifBlank { null })?.let { "Dogs" to it },
)

/** DOC tracks at the walk's start: the lines the map draws for it, each one tap from its own page. */
@Composable
private fun ColumnScope.TracksHere(at: nz.bushline.shared.geo.LatLon, doc: DocSnapshot?, actions: ShellActions) {
    val tracks = remember(at, doc) { doc?.tracksAt(at).orEmpty() }
    if (tracks.isEmpty()) return
    Section("Tracks here")
    tracks.forEachIndexed { i, t ->
        val length = doc?.tracks?.firstOrNull { it.id == t.id }?.lengthMeters
        ListRow(t.name, length?.let { Units.distance(it) }, null, onClick = { actions.update { it.selectTrack(t.id) } },
            leading = { KindMark(DocKind.Track) }, divider = i != tracks.lastIndex)
    }
}

/** The track page's DOC walks: walks that start on this track, each opening DOC's description of it. */
@Composable
fun ColumnScope.WalksOnTrack(t: DocTrack, guide: DocGuide?, actions: ShellActions) {
    val walks = remember(t, guide) { guide?.let { walksOn(it.walks, t) }.orEmpty() }
    if (walks.isEmpty()) return
    Section("DOC walks")
    walks.forEachIndexed { i, w ->
        ListRow(w.name, walkLine(w), null, onClick = { actions.update { it.open(Route.DocWalk(w.id)) } },
            leading = { KindMark(DocKind.Walk) }, divider = i != walks.lastIndex)
    }
}
