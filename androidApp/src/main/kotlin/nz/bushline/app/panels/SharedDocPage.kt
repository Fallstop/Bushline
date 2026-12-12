package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import nz.bushline.app.search.SearchHit
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.GeoLink
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.isCampsite
import nz.bushline.app.shell.point
import nz.bushline.app.shell.track
import nz.bushline.app.theme.Icons
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange

/** The local, verified DOC record owns the title, position and line. A sender's map centre
 * is just a fallback, offered separately when this edition has no matching record. */
@Composable
private fun resolve(link: GeoLink.Doc, live: LiveUi): SearchHit? = remember(link.id, live.doc, live.guide) {
    val id = link.id
    if (id.startsWith("doc-walk:")) {
        val ref = live.guide?.ref(id) ?: return@remember null
        return@remember ref.at?.let { SearchHit(ref.name, it, 0.0, 0, id, DocKind.Walk) }
    }
    val doc = live.doc ?: return@remember null
    doc.point(id)?.let {
        return@remember SearchHit(it.name, it.position, 0.0, 0, id, if (doc.isCampsite(it)) DocKind.Campsite else DocKind.Hut)
    }
    val track = doc.track(id) ?: return@remember null
    val start = track.parts.firstNotNullOfOrNull { it.firstOrNull() } ?: return@remember null
    SearchHit(track.name, start, 0.0, 0, id, DocKind.Track)
}

@Composable
private fun unavailable(link: GeoLink.Doc, live: LiveUi): String {
    val guide = link.id.startsWith("doc-walk:")
    return when {
        if (guide) live.guide != null else live.doc != null -> "This item isn’t in the DOC data on this phone."
        !live.net.online -> "DOC details aren’t on this phone. Connect to load them."
        !guide -> docMissing(live.doc) ?: "Looking up the DOC item…"
        !live.hasServer || live.net.serverDown -> "The DOC guide is unavailable."
        else -> "Looking for this walk in the DOC guide…"
    }
}

@Composable
fun ColumnScope.SharedDocPage(link: GeoLink.Doc, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val hit = resolve(link, live)
    if (hit != null) {
        LaunchedEffect(hit) { showResult(hit, actions, live) }
        return
    }
    PeekArea {
        Header("Shared DOC link", unavailable(link, live), nav)
        link.hint?.let { at ->
            ActionButton("Show shared coordinates", Icons.Pin, onClick = {
                actions.update { it.open(Route.Pin(at)) }
                actions.command(MapCommand.CenterOn(at.lat, at.lon))
            })
        }
    }
}

@Composable
internal fun ColumnScope.SharedDocResult(
    link: GeoLink.Doc, live: LiveUi, actions: ShellActions, picking: Boolean, done: () -> Unit,
    onPick: ((LatLon, String?, Boolean) -> Unit)?,
) {
    val hit = resolve(link, live)
    val kind = hit?.kind
    Section("Shared DOC link")
    if (hit == null || kind == null) {
        Note(unavailable(link, live))
        if (!picking) link.hint?.let { at ->
            ListRow("Show shared coordinates", Exchange.coordinates(at), null, {
                done()
                actions.update { it.open(Route.Pin(at)) }
                actions.command(MapCommand.CenterOn(at.lat, at.lon))
            })
        }
        return
    }
    if (picking && (kind == DocKind.Track || kind == DocKind.Walk)) {
        Note("This link opens a whole track. Choose a single point to add to your route.")
        return
    }
    ListRow(hit.name, "DOC ${kind.label} · ${Exchange.coordinates(hit.at)}", null, {
        done()
        if (!picking) showResult(hit, actions, live)
        else if (onPick != null) onPick(hit.at, hit.name, true)
        else {
            actions.update { it.back() }
            actions.addPoint(hit.at, hit.name, true)
            actions.command(MapCommand.CenterOn(hit.at.lat, hit.at.lon))
        }
    }, leading = { KindMark(kind) }, divider = false)
}
