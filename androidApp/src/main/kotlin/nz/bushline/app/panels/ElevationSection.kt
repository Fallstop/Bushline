package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.BushlineApplication
import nz.bushline.app.elevation.ProfileState
import nz.bushline.app.map.ProfileMarker
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon

/**
 * Terrain heights along a line from the map's elevation data: totals, a profile you can scrub to
 * find a point on the map, and plainly what the heights are measured against. Where the line has
 * [fileHeights] of its own (an imported GPX), they are a labelled alternative, never mixed in.
 * While following, [youFraction] places you along it and the page stays compact.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ElevationSection(
    parts: List<List<LatLon>>, source: SourceKind, title: String = "Elevation",
    fileHeights: List<List<LatLon>>? = null, youFraction: Double? = null, youTrusted: Boolean = true, compact: Boolean = false,
) {
    val graph = (LocalContext.current.applicationContext as BushlineApplication).graph
    val release by graph.tiles.release.collectAsStateWithLifecycle()
    val loaded by graph.tiles.loaded.collectAsStateWithLifecycle()
    val offline by graph.offline.state.collectAsStateWithLifecycle()
    var retry by remember { mutableIntStateOf(0) }
    val state by produceState<ProfileState>(ProfileState.Loading, parts, source, loaded, release?.release?.id, offline.installedHashes, retry) {
        value = graph.profiles.profile(parts, source)
    }
    val file = remember(fileHeights) { fileHeights?.let { ProfileSeries.ofParts(it) } }
    var useFile by rememberSaveable(parts) { mutableStateOf(false) }
    // Read only by the readout and the chart's drawing, so scrubbing does not recompose the section.
    val cursor = remember(parts) { mutableStateOf<Double?>(null) }
    DisposableEffect(parts) { onDispose { ProfileMarker.at.value = null } }

    Section(title)
    if (file != null) SourceSwitch(useFile) { useFile = it; cursor.value = null; ProfileMarker.at.value = null }
    val ready = state as? ProfileState.Ready
    if (useFile && file != null) return FileHeights(file, parts, cursor)
    when (val s = state) {
        ProfileState.Loading -> return Text("Reading heights from the map…", style = Type.meta)
        ProfileState.NoRelease -> return Text("No map release on this phone yet, so no heights.", style = Type.meta)
        ProfileState.NoElevation -> return Text("This map release has no elevation data.", style = Type.meta)
        ProfileState.Unsupported -> return Text("This map release packs its heights in a way this version of Bushline can't read.", style = Type.meta)
        is ProfileState.Refused -> return Text("No profile: ${s.reason.lowercase()}.", style = Type.meta)
        is ProfileState.Ready -> Unit
    }
    val p = ready!!.profile
    val text = remember(p, ready.index) { ProfileText(p, ready.index) }
    val you = youFraction?.let { it.coerceIn(0.0, 1.0) * p.length }
    if (!p.hasHeights) {
        Text(text.noHeights(), style = Type.meta)
        if (text.offlineMetres > 0) RetryRow { retry++ }
        return
    }
    if (compact && you != null) {
        val (up, down) = p.climb(you, p.length)
        Stats(listOf("Terrain here" to (p.elevationAt(you)?.let { "${Units.number(it)} m" } ?: "—"),
            "Climb left" to "${Units.number(up)} m", "Descent left" to "${Units.number(down)} m"))
    } else Stats(listOf("Distance" to Units.distance(p.length), "Climb" to "${Units.number(p.ascentMetres)} m",
        "Descent" to "${Units.number(p.descentMetres)} m", "Highest" to "${Units.number(p.maxMetres!!)} m", "Lowest" to "${Units.number(p.minMetres!!)} m"))
    if (!compact) Readout(cursor, p::elevationAt)
    val series = remember(p) { ProfileSeries.of(p) }
    ProfileChart(series, height = if (compact) 96.dp else 132.dp, cursor = { cursor.value }, you = you, youTrusted = youTrusted,
        elevationAt = p::elevationAt, description = text.description(), readout = { d -> readout(d, p::elevationAt) },
        onScrub = { d -> cursor.value = d; ProfileMarker.at.value = p.positionAt(d) })
    FlowRow(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Flag(text.datumFlag(), warn = text.datumWarn)
        // Following reads terrain at a matched position, which is only approximately where the DEM is.
        if (compact) Flag("Terrain at approximate position")
    }
    text.notes().forEach { Note(it) }
    if (text.offlineMetres > 0 || p.degraded) RetryRow { retry++ }
    if (!compact) {
        Fact("Sampled", text.sampling())
        text.unverifiedSources()?.let { Fact("Unverified", it) }
        text.credit()?.let { Fact("Heights from", it) }
        Fact("Alignment", "Approximate: map positions are taken as NZGD2000 with no datum shift")
    }
}

@Composable
private fun FileHeights(file: ProfileSeries, parts: List<List<LatLon>>, cursor: MutableState<Double?>) {
    // Climb counts only parts with a height at every point, each on its own, never across a gap.
    val climbs = remember(parts) { parts.mapNotNull { nz.bushline.shared.route.ElevationProfile.from(it) } }
    Stats(listOf("Distance" to Units.distance(file.length), "Climb" to "${Units.number(climbs.sumOf { it.ascent })} m",
        "Descent" to "${Units.number(climbs.sumOf { it.descent })} m", "Highest" to "${Units.number(file.max!!)} m", "Lowest" to "${Units.number(file.min!!)} m"))
    Readout(cursor) { heightAt(file, it) }
    ProfileChart(file, cursor = { cursor.value }, elevationAt = { heightAt(file, it) }, readout = { d -> readout(d) { heightAt(file, it) } },
        onScrub = { d -> cursor.value = d; ProfileMarker.at.value = positionAlong(parts, d) },
        description = "Heights from the imported file, ${Units.number(file.min!!)} to ${Units.number(file.max!!)} metres, datum unknown")
    Row(Modifier.padding(top = 2.dp)) { Flag("Heights from the file · datum unknown", warn = true) }
    Note("These are the heights written in the file, often a phone's GNSS height above the ellipsoid, which can sit tens of metres from sea-level heights. They are shown as they are and never mixed with the map's terrain.")
    if (file.gaps.isNotEmpty()) Note("Parts of the file without a height at every point are left as gaps.")
}

@Composable
private fun SourceSwitch(useFile: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(Modifier.padding(bottom = 6.dp).clip(shape).background(Alidade.Tint, shape).selectableGroup().testTag("height-source")) {
        listOf(false to "Map terrain", true to "File heights").forEach { (file, label) ->
            val on = file == useFile
            Text(label, style = Type.label.copy(color = if (on) Alidade.Paper else Alidade.Ink, fontSize = 13.sp),
                modifier = Modifier.heightIn(min = 48.dp).clip(shape).background(if (on) Alidade.Ink else Alidade.Tint, shape)
                    .selectable(on, role = Role.RadioButton) { onChange(file) }.padding(horizontal = 14.dp, vertical = 10.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stats(items: List<Pair<String, String>>) {
    // Wraps at large font sizes instead of clipping five columns.
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (label, value) ->
            Column {
                Text(value, style = Type.number)
                Text(label.uppercase(), style = Type.eyebrow.copy(fontSize = 9.5.sp, letterSpacing = 0.8.sp))
            }
        }
    }
}

private fun readout(d: Double, heightAt: (Double) -> Double?) = "${Units.distance(d)} · " + (heightAt(d)?.let { "${Units.number(it)} m" } ?: "no height here")

@Composable
private fun Readout(cursor: State<Double?>, heightAt: (Double) -> Double?) {
    val value = cursor.value?.let { readout(it, heightAt) }
    Text(value ?: "Touch the profile to find that point on the map", modifier = Modifier.padding(top = 6.dp),
        style = if (value != null) Type.mono.copy(color = Alidade.MarkerInk) else Type.small)
}

@Composable
private fun RetryRow(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { ActionButton("Try again", null, onClick = onRetry) }
}

private fun heightAt(s: ProfileSeries, d: Double): Double? {
    val run = s.runs.firstOrNull { it.first().first <= d && d <= it.last().first } ?: return null
    val i = run.indexOfFirst { it.first >= d }.coerceAtLeast(1)
    val (d0, h0) = run[i - 1]; val (d1, h1) = run[i]
    return if (d1 == d0) h1 else h0 + (h1 - h0) * (d - d0) / (d1 - d0)
}

/** Where [d] falls along [parts] laid end to end, matching how both profiles count distance. */
fun positionAlong(parts: List<List<LatLon>>, d: Double): LatLon? {
    var left = d
    for (part in parts.filter { it.size >= 2 }) for (i in 1 until part.size) {
        val seg = nz.bushline.shared.geo.Geodesy.distance(part[i - 1], part[i])
        if (left <= seg) { val f = if (seg > 0) left / seg else 0.0; val a = part[i - 1]; val b = part[i]
            return LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f) }
        left -= seg
    }
    return parts.lastOrNull()?.lastOrNull()
}
