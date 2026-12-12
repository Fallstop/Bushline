package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.shared.geo.BoundingBox
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.FollowDefaults
import nz.bushline.app.shell.LegText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.track
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.tracking.SessionState
import nz.bushline.shared.tracking.TravelDirection

/** Choose one continuous piece and a direction before requesting location or starting a recording. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.FollowPage(trackId: String, state: ShellState, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val draft = state.draft?.takeIf { it.trackId == trackId } ?: return Header("Follow", null, nav)
    val saved = draft.saved
    val source = saved?.source
    val track = remember(doc, trackId) { if (saved == null) doc?.track(trackId) else null }
    if (source == null && (track == null || draft.partIndex !in track.parts.indices)) return Header("Follow", null, nav)
    val guideId = remember(trackId, live.guide, live.yours.routes) {
        if (trackId.startsWith("route:")) live.yours.routes.firstOrNull { it.id == trackId.removePrefix("route:") }?.guideId
        else trackId.takeIf { live.guide?.has(it) == true }
    }
    val name = source?.name ?: requireNotNull(track).name
    val count = source?.pieces?.size ?: requireNotNull(track).parts.size
    val base = remember(saved, track, doc?.revision, draft.partIndex) {
        saved?.whole ?: track?.let { SectionChoice.definition(it, requireNotNull(doc).revision, SectionDraft(trackId, draft.partIndex)) }
    }
    val def = base?.let(draft::applyTo)
    val length = base?.endMetres ?: 0.0
    val distance = if (def == null) 0.0 else def.endMetres - def.startMetres
    val whole = distance >= length - 1
    val reversed = draft.direction == TravelDirection.REVERSE
    val scope = rememberCoroutineScope()
    var preparing by remember(trackId) { mutableStateOf(false) }
    val set = { d: SectionDraft -> actions.update { if (it.route == state.route) it.copy(draft = d) else it } }
    val busy = live.recording?.let { it.state != SessionState.STOPPED } == true
    val way = if (reversed) "Reverse" else "Forward"
    val ends = track?.let { FollowDefaults.ends(it, draft.partIndex, draft.direction) }
    val here = FollowDefaults.near(live)
    val nearest = ends != null && here != null && Geodesy.distance(ends.first, ends.second) >= 50 &&
        Geodesy.distance(here, ends.first) <= Geodesy.distance(here, ends.second)
    val description = when {
        ends == null -> if (count > 1) "Piece ${draft.partIndex + 1} of $count · $way" else way
        !whole -> way
        Geodesy.distance(ends.first, ends.second) < 50 -> "Loop · $way"
        else -> {
            val from = FollowDefaults.endName(ends.first, ends.second, doc)
            val to = FollowDefaults.endName(ends.second, ends.first, doc)
            "from $from to $to"
        }
    }
    PeekArea {
        val range = Units.distance(distance) + if (whole) "" else " of ${Units.distance(length)}"
        Header(name, if (def != null) "$range · $description" else description, nav.copy(nested = true), kicker = "Follow")
        guideId?.let { id -> live.guide?.let { GuideAlertsFor(it, id, null, compact = actions) } }
        remember(def) { def?.let { LegText.warning(it) } }?.let { Trackless(it) }
        if (nearest && whole) Text("Starts at the end nearest you.", style = Type.small, modifier = Modifier.padding(top = 4.dp))
        when {
            def == null -> Note("This piece is too long or too close to a pole to follow. Choose a different piece or edit the line.")
            distance < 1 -> Note("Move the ends apart to choose at least one metre.")
            busy -> Note("End the walk you're recording first.")
            live.location.access == LocationAccess.APPROXIMATE -> Note("Following needs precise location. Start walk asks for it.")
            else -> Text("Records your walk, even with the screen off.", style = Type.small, modifier = Modifier.padding(top = 4.dp))
        }
        ActionRow {
            ActionButton(if (preparing) "Preparing…" else "Start walk", Icons.Play, primary = true,
                modifier = Modifier.testTag("start-walk"), enabled = !busy && !preparing && distance >= 1, onClick = {
                    if (def != null) {
                        val title = name + if (count > 1) " (piece ${draft.partIndex + 1})" else ""
                        val start = saved?.drawing?.startPoint(def) ?: when {
                            !reversed && def.startMetres == 0.0 -> def.vertices.first().point
                            reversed && def.endMetres == length -> def.vertices.last().point
                            else -> null
                        }
                        if (start != null) actions.live.startFollowing(def, title, start)
                        else scope.launch {
                            preparing = true
                            val point = withContext(Dispatchers.Default) { SectionChoice.startPoint(def) }
                            preparing = false
                            actions.live.startFollowing(def, title, point)
                        }
                    }
                })
            ActionButton("Other way", Icons.Swap, enabled = !preparing && def != null, onClick = {
                set(draft.copy(direction = if (reversed) TravelDirection.FORWARD else TravelDirection.REVERSE))
            })
            if (def != null) RoundIcon(Icons.Frame, "Show the selected stretch", {
                scope.launch {
                    withContext(Dispatchers.Default) { BoundingBox.around(SectionChoice.line(def)) }?.let(actions.frame)
                }
            })
        }
        if (def != null && distance >= 1.0) NextStop(def, doc, actions, live.guide, preview = true)
    }
    if (saved?.namesOmitted == true) Note("Too many point names for the recording. They stay with the saved route.")
    if (saved?.simplified == true && def != null) Note("This piece has over 112,000 points. Follow uses a shorter copy that may miss tight bends. The original stays in your Library.")
    if (track?.isDefaultGeometry == true) Note("This line is approximate in places. Follow the track and its markers on the ground.")
    if (track?.clipped == true) Note("The map's DOC data stops part-way along this track, so the line may end early.")
    if (count > 1) {
        Section("Which piece")
        Text(if (guideId != null) "DOC maps this walk in $count pieces. They may branch or have gaps."
            else if (track != null) "DOC maps this track in $count separate pieces. Bushline follows one at a time."
            else "Gaps separate these pieces. Choose one to follow.", style = Type.meta)
        val option = @Composable { i: Int ->
            val metres = remember(source, track, i) { source?.pieces?.get(i)?.length ?: SectionChoice.partLength(requireNotNull(track), i) }
            Choice("Piece ${i + 1}", Units.distance(metres), i == draft.partIndex) {
                if (!preparing && i != draft.partIndex) {
                    preparing = true
                    scope.launch {
                        val next = withContext(Dispatchers.Default) {
                            source?.select(i, draft.direction) ?: SectionDraft(trackId, i, draft.direction)
                        }
                        set(next)
                        (next.saved?.bounds ?: track?.parts?.get(i)?.let(BoundingBox::around))?.let(actions.frame)
                        preparing = false
                    }
                }
            }
        }
        val row = Modifier.padding(top = 4.dp).selectableGroup()
        if (count <= 4) FlowRow(row, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(count) { option(it) }
        } else LazyRow(row, rememberLazyListState(draft.partIndex), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count) { option(it) }
        }
    }
    if (def != null && length > 1) Disclosure("Only part of the way", Modifier.testTag("part-of-the-way")) {
        Text("Drag the ends to walk a shorter stretch. Left is where you start.", style = Type.meta)
        // Shown in walking order, so the left thumb is always where the walk begins.
        val a = if (reversed) length - def.endMetres else def.startMetres
        val b = if (reversed) length - def.startMetres else def.endMetres
        Stretch(a.toFloat(), b.toFloat(), length.toFloat().coerceAtLeast(1f), "Walk from ${Units.distance(a)} to ${Units.distance(b)} along the track") { r ->
            val s = r.start.toDouble()
            val e = r.endInclusive.toDouble()
            set(if (reversed) draft.copy(startMetres = length - e, endMetres = length - s) else draft.copy(startMetres = s, endMetres = e))
        }
        Row(Modifier.fillMaxWidth()) {
            Text("Start at ${Units.distance(a)}", style = Type.small, modifier = Modifier.weight(1f))
            Text("Finish at ${Units.distance(b)}", style = Type.small, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
    }
    Note("Pause or end the recording here or from the notification.")
}

@Composable
private fun Choice(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.clip(shape).background(if (selected) Alidade.Tint else Alidade.Sheet)
                .border(if (selected) 1.5.dp else 1.dp, if (selected) Alidade.Ink else Alidade.Line, shape).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = Type.label.copy(fontSize = 13.sp, color = if (selected) Alidade.Ink else Alidade.Ink2))
            Text("  $detail", style = Type.small)
        }
    }
}

/** A thin rule with two small thumbs, closer to a ruler than Material's chunky default. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Stretch(start: Float, end: Float, max: Float, label: String, onChange: (ClosedFloatingPointRange<Float>) -> Unit) {
    val thumb = @Composable { _: RangeSliderState ->
        Box(Modifier.size(22.dp).shadow(3.dp, CircleShape).background(Alidade.Paper, CircleShape).border(2.dp, Alidade.Ink, CircleShape))
    }
    RangeSlider(
        value = start..end, valueRange = 0f..max, onValueChange = onChange,
        startThumb = thumb, endThumb = thumb,
        track = { st ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val span = (st.valueRange.endInclusive - st.valueRange.start).coerceAtLeast(1f)
                val a = (st.activeRangeStart - st.valueRange.start) / span * size.width
                val b = (st.activeRangeEnd - st.valueRange.start) / span * size.width
                val r = CornerRadius(size.height / 2)
                drawRoundRect(Alidade.Line, cornerRadius = r)
                drawRoundRect(Alidade.Ink, topLeft = Offset(a, 0f), size = Size(b - a, size.height), cornerRadius = r)
            }
        },
        modifier = Modifier.fillMaxWidth().systemGestureExclusion().semantics { contentDescription = label },
    )
}
