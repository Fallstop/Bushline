package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.PlanLegs
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.rememberPreview
import nz.bushline.app.theme.Type
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner

/** Opening this panel opts in to terrain reads. A new line tears down the old chart and marker
 * immediately, so no height or time can be attributed to the wrong shape while routing. */
/** A half-height chart leaves the route visible. The map is in inspection mode here,
 * so touching it while tracing a climb cannot append a waypoint to the draft. */
@Composable
fun ColumnScope.PlanProfilePage(state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val plan = state.plan ?: return Header("Route unavailable", null, nav)
    val preview = actions.preview ?: rememberPreview(plan, remember(doc) { PlanLegs(doc) })
    val legs = preview.legs
    PeekArea { Header("Route profile", plan.name.ifBlank { null }, nav) }
    if (!preview.ready || actions.placing) {
        Text("Waiting for the route…", style = Type.meta)
        return
    }
    key(remember(legs) { Any() }) {
        val parts by produceState<List<List<LatLon>>?>(null) {
            val (lines, bounds) = withContext(Dispatchers.Default) {
                val lines = RoutePlanner.parts(legs).map(RoutePlanner::line)
                lines to BoundingBox.around(lines.asSequence().flatten().asIterable())
            }
            if (state.route == Route.PlanProfile) bounds?.let(actions.frame)
            value = lines
        }
        val lines = parts
        if (lines == null) Text("Preparing the profile…", style = Type.meta)
        else {
            val source = if (legs.any { it.mode == LegMode.IMPORTED }) SourceKind.DOCUMENTED_GEOMETRY else SourceKind.MAP_SELECTION
            val profile = rememberProfile(lines, source)
            val state by profile.state
            val items = remember(state) { lineReadings(RoutePlanner.length(legs), legs, state) }
            Readings(items, ReadingsKind.Line)
            ElevationSection(lines, source, title = "", profile = profile, stats = false, below = { LineStops(lines, doc, actions, live.guide) }) {
                if (items.size == 4) WalkingRule()
            }
        }
    }
}
