package nz.bushline.app.panels

import androidx.compose.ui.semantics.contentDescription

import androidx.compose.ui.semantics.clearAndSetSemantics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
 * Terrain heights along a line from the map's elevation data: climb and height range, a profile you
 * can scrub to find a point on the map, then the page's [below] content. How the heights were made,
 * with the page's [about] facts, sits in one closed "About this data" row at the end. A line's own
 * [fileHeights] (an imported GPX) are a labelled alternative, never mixed in. While following,
 * [youFraction] places you along it and the section stays compact. A page that leads with climb and
 * descent passes its [profile] and turns [stats] off; the chart's scale already gives the highest and lowest.
 */
@Composable
fun ElevationSection(
    parts: List<List<LatLon>>, source: SourceKind, title: String = "Elevation",
    fileHeights: List<List<LatLon>>? = null, youFraction: Double? = null, youTrusted: Boolean = true, compact: Boolean = false,
    profile: ProfileHandle? = null,
    stats: Boolean = true,
    below: @Composable () -> Unit = {},
    about: (@Composable () -> Unit)? = null,
) {
    val handle = profile ?: rememberProfile(parts, source)
    val state by handle.state
    val file = remember(fileHeights) { fileHeights?.let { FileProfile.of(it) } }
    var useFile by rememberSaveable(parts) { mutableStateOf(false) }
    // Read only by the readout and the chart's drawing, so scrubbing does not recompose the section.
    val cursor = remember(parts) { mutableStateOf<Double?>(null) }
    DisposableEffect(parts) { onDispose { ProfileMarker.at.value = null } }
    val ready = state as? ProfileState.Ready
    val text = ready?.let { r -> remember(r.profile, r.index) { ProfileText(r.profile, r.index) } }
    val aboutRow = @Composable {
        below()
        if (!compact && (about != null || text != null)) Disclosure("About this data", Modifier.testTag("about-data")) {
            if (text != null && ready.profile.hasHeights) HeightFacts(text)
            about?.invoke()
        }
    }

    Section(title)
    if (file != null) SourceSwitch(useFile) { useFile = it; cursor.value = null; ProfileMarker.at.value = null }
    if (useFile && file != null) { FileHeights(file, parts, cursor); return aboutRow() }
    val waiting = when (val s = state) {
        ProfileState.Loading -> "Reading heights from the map…"
        ProfileState.NoRelease -> "Heights come with the map, which isn't on this phone yet."
        ProfileState.NoElevation, ProfileState.Unsupported -> "This version of the map has no heights Bushline can read."
        is ProfileState.Refused -> "No profile: ${s.reason.lowercase()}."
        is ProfileState.Ready -> null
    }
    if (waiting != null) { Text(waiting, style = Type.meta); return aboutRow() }
    val p = ready!!.profile
    val you = youFraction?.let { it.coerceIn(0.0, 1.0) * p.length }
    if (!p.hasHeights) {
        Text(text!!.noHeights(), style = Type.meta)
        if (text.offlineMetres > 0) RetryRow(handle.retry)
        return aboutRow()
    }
    if (compact && you != null) {
        val (up, down) = p.climb(you, p.length)
        Stats(listOf((if (youTrusted) "Height here" else "At last match") to (p.elevationAt(you)?.let { "${Units.number(it)} m" } ?: "—"),
            "Climb left" to "${Units.number(up)} m", "Descent left" to "${Units.number(down)} m"))
    } else if (stats) Stats(listOf("Climb" to "${Units.number(p.ascentMetres)} m", "Descent" to "${Units.number(p.descentMetres)} m",
        "Highest" to "${Units.number(p.maxMetres!!)} m", "Lowest" to "${Units.number(p.minMetres!!)} m"))
    val series = remember(p) { ProfileSeries.of(p) }
    ProfileChart(series, height = if (compact) 96.dp else 132.dp, cursor = { cursor.value }, you = you, youTrusted = youTrusted,
        elevationAt = p::elevationAt, description = text!!.description(), readout = { d -> readout(d, p::elevationAt) },
        onScrub = { d -> cursor.value = d; ProfileMarker.at.value = p.positionAt(d) })
    if (!compact) Readout(cursor, p::elevationAt)
    text.notes().forEach { Note(it) }
    if (text.offlineMetres > 0 || p.degraded) RetryRow(handle.retry)
    aboutRow()
}

/** A line's terrain profile, and a way to ask for it again after tiles failed. */
class ProfileHandle(val state: State<ProfileState>, val retry: () -> Unit)

/** The profile of [parts], read off the main thread and again whenever the map's heights may have changed. */
@Composable
fun rememberProfile(parts: List<List<LatLon>>, source: SourceKind): ProfileHandle {
    val graph = (LocalContext.current.applicationContext as BushlineApplication).graph
    val release by graph.tiles.release.collectAsStateWithLifecycle()
    val loaded by graph.tiles.loaded.collectAsStateWithLifecycle()
    val offline by graph.offline.state.collectAsStateWithLifecycle()
    var retry by remember { mutableIntStateOf(0) }
    val state = produceState<ProfileState>(ProfileState.Loading, parts, source, loaded, release?.release?.id, offline.installedHashes, retry) {
        value = graph.profiles.profile(parts, source)
    }
    return remember(state) { ProfileHandle(state) { retry++ } }
}

/**
 * The map's terrain height at [at], or null while it is read or where there is none. Sampled as the start of
 * a two-metre line, so it goes through the same tiles, datum checks and cache as every profile.
 */
@Composable
fun rememberPointHeight(at: LatLon, source: SourceKind): Double? {
    val parts = remember(at) { listOf(listOf(at, LatLon(at.lat, at.lon + 2.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(at.lat)))))) }
    val state by rememberProfile(parts, source).state
    return (state as? ProfileState.Ready)?.profile?.takeIf { it.hasHeights }?.elevationAt(0.0)
}

/** How these heights were made: what they are measured from, how finely, and from whose survey. */
@Composable
private fun HeightFacts(text: ProfileText) {
    Fact("Heights", text.datum())
    Fact("Detail", text.sampling())
    text.unverifiedSources()?.let { Fact("Unchecked", it) }
    text.credit()?.let { Fact("Heights from", it) }
    Fact("Line position", "Approximate: map positions are used as they are, with no datum shift")
}

@Composable
private fun FileHeights(file: FileProfile, parts: List<List<LatLon>>, cursor: MutableState<Double?>) {
    val series = remember(file) { file.series() }
    Stats(listOf("Climb" to "${Units.number(file.ascent)} m", "Descent" to "${Units.number(file.descent)} m",
        "Highest" to "${Units.number(file.max!!)} m", "Lowest" to "${Units.number(file.min!!)} m"))
    ProfileChart(series, cursor = { cursor.value }, elevationAt = file::heightAt, readout = { d -> readout(d, file::heightAt) },
        onScrub = { d -> cursor.value = d; ProfileMarker.at.value = positionAlong(parts, d) },
        description = "Heights from the imported file, ${Units.number(file.min!!)} to ${Units.number(file.max!!)} metres")
    Readout(cursor, file::heightAt)
    Note("These are the heights written in the file, often from a phone's GPS. They can be tens of metres off the map's heights.")
    if (file.hasGaps) Note("Parts of the file without heights are left as gaps.")
}

@Composable
private fun SourceSwitch(useFile: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(Modifier.padding(bottom = 6.dp).clip(shape).background(Alidade.Tint, shape).selectableGroup().testTag("height-source")) {
        listOf(false to "Map terrain", true to "File heights").forEach { (file, label) ->
            val on = file == useFile
            Text(label, style = Type.label.copy(color = if (on) Alidade.Ink else Alidade.Ink3, fontSize = 13.sp),
                modifier = Modifier.heightIn(min = 48.dp).clip(shape).background(if (on) Alidade.Paper else Alidade.Tint, shape)
                    .border(1.dp, if (on) Alidade.Line else Alidade.Tint, shape)
                    .selectable(on, role = Role.RadioButton) { onChange(file) }.padding(horizontal = 14.dp, vertical = 10.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stats(items: List<Pair<String, String>>) {
    // Equal columns that always fit; at large text sizes they wrap two to a line instead.
    val large = largeText()
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (large) 2 else items.size) {
        items.forEach { (label, value) ->
            // Read as "Climb 489 m", label first, in one swipe.
            Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "$label $value" }) {
                Text(value, style = Type.number.copy(fontSize = 17.sp))
                Text(label, style = Type.small)
            }
        }
    }
}

private fun readout(d: Double, heightAt: (Double) -> Double?) = "${Units.distance(d)} along · " + (heightAt(d)?.let { "${Units.number(it)} m high" } ?: "no height here")

@Composable
private fun Readout(cursor: State<Double?>, heightAt: (Double) -> Double?) {
    val value = cursor.value?.let { readout(it, heightAt) }
    // Blank until the chart is touched, holding its line so the page does not jump.
    Text(value ?: "", modifier = Modifier.padding(top = 4.dp), style = Type.small.copy(color = Alidade.MarkerInk, fontFeatureSettings = "tnum"))
}

@Composable
private fun RetryRow(onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { ActionButton("Try again", null, onClick = onRetry) }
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
