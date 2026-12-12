package nz.bushline.app.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.map.AreaFeatures
import nz.bushline.app.map.AreaLook
import nz.bushline.app.map.AreaShape
import nz.bushline.app.offline.AreaJobUi
import nz.bushline.app.offline.AreaUi
import nz.bushline.app.offline.JobPhase
import nz.bushline.app.shell.Route
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.tileapi.Point

/** The map's share of Offline maps: [json] for [nz.bushline.app.map.AreaOverlay], and an area that just finished. */
data class AreaMapData(val json: String = AlidadeStyle.EMPTY, val flash: String? = null)

private val OFFLINE_ROUTES = setOf<Route>(Route.Offline, Route.NewArea)
fun Route.isOffline() = this in OFFLINE_ROUTES || this is Route.Area

/** Opening Offline maps frames every area once; coming back from one of its own pages leaves the map where it is. */
internal object OfflineFraming { var framed = false }

/**
 * Areas on the map while an Offline maps page is open (decision 9: not an overlay to manage). The page's
 * list and the map are one thing: each ring carries its name and state, and a download fills in as it lands.
 */
@Composable
fun areaOverlay(route: Route, loop: nz.bushline.app.shell.MeasuredLoop? = null): AreaMapData {
    if (route == Route.Plan && loop?.km2 != null) return remember(loop) {
        AreaMapData(AreaFeatures.build(listOf(AreaShape("measure", "", loop.ring, AreaLook.Ready, null, chosen = true)), grid = false))
    }
    val offline = offlineAreas()
    if (!route.isOffline()) {
        OfflineFraming.framed = false
        return AreaMapData()
    }
    if (route == Route.NewArea) {
        val draft by offline.draft.collectAsStateWithLifecycle()
        val ring = draft?.takeIf { it.trip != null || it.drawing != null }?.ring
        if (ring != null) return remember(ring) {
            AreaMapData(AreaFeatures.build(listOf(AreaShape("trip", "", ring, AreaLook.Ready, null, chosen = true)), grid = false))
        }
    }
    val ui by offline.state.collectAsStateWithLifecycle()
    val fills by offline.fills.collectAsStateWithLifecycle()
    var flash by remember { mutableStateOf<String?>(null) }
    val downloading = remember { HashSet<String>() }
    // Only observe large progress updates while the offline overlay is on screen.
    androidx.compose.runtime.LaunchedEffect(ui.areas) {
        ui.areas.forEach { a ->
            if (a.job != null) downloading += a.id
            else if (downloading.remove(a.id) && a.installed != null) flash = "${a.id}@${System.nanoTime()}"
        }
    }
    val chosen = (route as? Route.Area)?.id
    val grid = DebugLooks.fillGrid
    // Built off the main thread: a running download changes it twice a second.
    val json by androidx.compose.runtime.produceState(AlidadeStyle.EMPTY, ui.areas, fills, chosen) {
        val shapes = ui.areas.map { a -> AreaShape(a.id, mapLabel(a), a.record.ring, look(a.job), fills[a.id], a.id == chosen) }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            nz.bushline.app.Perf.span("areas.features") { AreaFeatures.build(shapes, grid) }
        }
    }
    return AreaMapData(json, flash)
}

fun look(job: AreaJobUi?): AreaLook = when (job?.phase) {
    null -> AreaLook.Ready
    JobPhase.Running -> AreaLook.Running
    JobPhase.Queued, JobPhase.Starting -> AreaLook.Queued
    JobPhase.WaitingForNetwork, JobPhase.WaitingForUnmetered -> AreaLook.Waiting
    JobPhase.Paused, JobPhase.Cancelled -> AreaLook.Paused
    JobPhase.Failed -> AreaLook.Failed
}

/** A ring's label: the name, and under it the state when it isn't simply ready. */
fun mapLabel(a: AreaUi): String = listOfNotNull(a.name, a.job?.let { stateWord(it) }).joinToString("\n")

/** One or two words for a download's state, as the map and the rows say it. */
fun stateWord(job: AreaJobUi): String = when (job.phase) {
    JobPhase.Running -> "${percent(job)}%"
    JobPhase.Queued, JobPhase.Starting -> "Queued"
    JobPhase.WaitingForNetwork -> "No connection"
    JobPhase.WaitingForUnmetered -> "Unmetered only"
    JobPhase.Paused -> "Paused"
    JobPhase.Cancelled -> "Stopped"
    JobPhase.Failed -> "Didn't finish"
}

fun percent(job: AreaJobUi): Int = if (job.totalBytes > 0) (job.doneBytes * 100 / job.totalBytes).toInt().coerceIn(0, 100) else 0

fun bounds(rings: List<List<Point>>): BoundingBox? {
    val all = rings.flatten().takeIf { it.isNotEmpty() } ?: return null
    return BoundingBox(all.minOf { it.lon }, all.minOf { it.lat }, all.maxOf { it.lon }, all.maxOf { it.lat })
}

/** How far the running download has got, or null when none runs: for the one quiet sign of it on Home. */
@Composable
fun runningFraction(): Float? {
    val ui by offlineAreas().state.collectAsStateWithLifecycle()
    val job = ui.areas.firstNotNullOfOrNull { a -> a.job?.takeIf { it.phase == JobPhase.Running } } ?: return null
    return if (job.totalBytes > 0) (job.doneBytes.toDouble() / job.totalBytes).toFloat() else 0f
}
