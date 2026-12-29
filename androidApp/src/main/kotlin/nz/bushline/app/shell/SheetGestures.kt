package nz.bushline.app.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val SETTLED = 0.5f
private val SnapSpring = spring(dampingRatio = 0.86f, stiffness = 420f, visibilityThreshold = SETTLED)

/** Ends the settling that is under way and leaves the sheet where it is. Another movement may start instead; that is no reason to give up the caller. */
internal suspend fun AnchoredDraggableState<Detent>.halt() {
    try { anchoredDrag { } } catch (e: CancellationException) { currentCoroutineContext().ensureActive() }
}

/** Resting on [to], or on the way there. Cut off in the frame it arrives, the sheet is in place but not settled, and the map is not told its height. */
internal fun AnchoredDraggableState<Detent>.isBoundFor(to: Detent) =
    if (isAnimationRunning) targetValue == to else settledValue == to && offset == anchors.positionOf(to)

/** Settles on [to] with the speed the finger left it, and stops there on arrival: past the top it would show the map under its foot. */
internal suspend fun AnchoredDraggableState<Detent>.glide(to: Detent, velocity: Float = 0f) = anchoredDrag(to) { anchors, latest ->
    val end = anchors.positionOf(latest)
    val from = offset
    if (end.isNaN() || from.isNaN() || from == end) return@anchoredDrag
    val at = Animatable(from, SETTLED)
    if (from < end) at.updateBounds(upperBound = end) else at.updateBounds(lowerBound = end)
    at.animateTo(end, SnapSpring, velocity) { dragTo(value, this.velocity) }
}

/**
 * Pulls on the page and on the handle, and presses while the sheet settles. This is not anchoredDraggable
 * because that takes every press on a settling sheet for a drag, so the button under the finger does nothing.
 * A pull says where it goes when the finger lets go, not on arrival, so nothing asked for on the way is lost.
 */
@Composable
internal fun Modifier.sheetGestures(sheet: SheetController, wanted: () -> Detent, onPull: (Detent) -> Unit): Modifier {
    val drag = sheet.drag
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pageFlick = with(density) { 600.dp.toPx() }
    val handleFlick = with(density) { 125.dp.toPx() }
    val settle: suspend (Float, Float) -> Unit = { v, flick ->
        val to = target(drag, v, flick)
        onPull(to)
        drag.glide(to, v)
    }
    val connection = remember(sheet, pageFlick) {
        // A list that comes to rest leaves the sheet to a finger that holds it, to where it is already going, and where it has settled.
        sheetScrollConnection(drag) { v ->
            val stays = drag.isBoundFor(drag.settledValue) && target(drag, v, pageFlick) == drag.settledValue
            if (!sheet.held && !drag.isAnimationRunning && !stays) settle(v, pageFlick)
        }
    }
    return this
        // A finger holds the settling sheet, so that the button stays under it. Without a pull the sheet then settles on.
        .pointerInput(sheet) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                sheet.held = true
                if (drag.isAnimationRunning) scope.launch(start = CoroutineStart.UNDISPATCHED) { drag.halt() }
                val at = drag.offset
                try {
                    while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit
                } finally {
                    sheet.held = false
                }
                if (drag.offset == at) {
                    if (!drag.isBoundFor(wanted())) scope.launch { drag.glide(wanted()) }
                    return@awaitEachGesture
                }
                // Pulled all the way, and the list may glide on for seconds before it says so: a touch in that time must find the sheet settled.
                drag.anchors.closestAnchor(drag.offset)?.let { if (drag.anchors.positionOf(it) == drag.offset) onPull(it) }
                // The finger that pulled can go before another that only rested on the sheet, and then nothing else settles it.
                scope.launch {
                    withFrameNanos { }
                    if (!sheet.held && !drag.isAnimationRunning) settle(0f, handleFlick)
                }
            }
        }
        .nestedScroll(connection)
        .draggable(rememberDraggableState { drag.dispatchRawDelta(it) }, Orientation.Vertical, onDragStopped = { v -> settle(v, handleFlick) })
}

/** A quick flick moves one detent in its direction; a slow release settles on the nearest. */
private fun target(drag: AnchoredDraggableState<Detent>, velocity: Float, fast: Float): Detent {
    val a = drag.anchors
    val at = drag.offset.takeUnless { it.isNaN() } ?: return drag.settledValue
    if (abs(velocity) < fast) return a.closestAnchor(at) ?: drag.settledValue
    return a.closestAnchor(at, searchUpwards = velocity > 0) ?: a.closestAnchor(at) ?: drag.settledValue
}

private fun sheetScrollConnection(drag: AnchoredDraggableState<Detent>, fling: suspend (Float) -> Unit) = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (available.y < 0 && source == NestedScrollSource.UserInput) Offset(0f, drag.dispatchRawDelta(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput) Offset(0f, drag.dispatchRawDelta(available.y)) else Offset.Zero

    /** Between two stops the flick is the sheet's, either way. Left to the list first, a flick down would find the sheet already back where it was. */
    override suspend fun onPreFling(available: Velocity): Velocity {
        val at = drag.offset.takeUnless { it.isNaN() } ?: return Velocity.Zero
        val between = drag.anchors.closestAnchor(at)?.let(drag.anchors::positionOf) != at
        return if (between || available.y < 0 && at > drag.anchors.minPosition()) { fling(available.y); available } else Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        fling(available.y)
        return available
    }
}
