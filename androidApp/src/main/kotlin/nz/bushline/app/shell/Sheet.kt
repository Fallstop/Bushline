package nz.bushline.app.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import nz.bushline.app.theme.Alidade
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** The sheet's drag state, hoisted so map controls can ride on its top edge. */
@Stable
class SheetController {
    val drag = AnchoredDraggableState(Detent.Peek)
    var containerPx by mutableIntStateOf(0)
        internal set

    /** The page the anchors were measured for: they stay the last page's until a new one is laid out. */
    var page by mutableStateOf<Route?>(null)
        internal set

    /** Hides the jump when anchors move under a settled sheet, decaying to zero; never affects dragging. */
    internal val correction = Animatable(0f)

    /** Sheet top in container pixels; reading it from a layout or draw lambda avoids recomposing per frame. */
    val top: Float get() = (drag.offset.takeUnless { it.isNaN() } ?: containerPx.toFloat()) + correction.value

    fun anchor(d: Detent): Float? = drag.anchors.positionOf(d).takeUnless { it.isNaN() }
}

/** A page opened again while it still slides away is not laid out anew, so what it last measured is kept with it. */
private class PageSize { var height = 0; var peek = 0 }

private val LocalPeek = staticCompositionLocalOf<(Int) -> Unit> { {} }

/** The part of a page shown at Peek; the sheet sizes its smallest detent to it. */
@Composable
fun ColumnScope.PeekArea(content: @Composable ColumnScope.() -> Unit) {
    val report = LocalPeek.current
    Column(Modifier.fillMaxWidth().onSizeChanged { report(it.height) }, content = content)
}

/** Long pages own the single vertical scroller. The header can leave the viewport on a small
 * screen, but always comes back when the ruler is dragged to the summary or an edit returns to it. */
@Composable
fun SheetList(
    detent: Detent?,
    loading: Boolean = false,
    heading: @Composable ColumnScope.() -> Unit,
    rows: LazyListScope.() -> Unit,
) {
    val state = rememberLazyListState()
    // The first layout may only have a header while a worker sorts the rows. LazyColumn
    // clamps its saved index to that header, so reapply the restored position once, on arrival.
    var pending by remember(state) {
        mutableStateOf(if (loading) state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset else null)
    }
    LaunchedEffect(detent, loading) {
        if (detent == null) return@LaunchedEffect
        if (detent == Detent.Peek) {
            pending = null
            state.scrollToItem(0)
        } else if (!loading) {
            pending?.let { (row, offset) -> if (row != 0 || offset != 0) state.scrollToItem(row, offset) }
            pending = null
        }
    }
    LazyColumn(Modifier.fillMaxWidth().testTag("sheet"), state = state) {
        item(contentType = "heading") { Column(Modifier.fillMaxWidth(), content = heading) }
        rows()
    }
}

/** Names what the handle will do next; short pages have no Full detent, so Half may collapse. */
fun grabLabel(current: Detent, next: Detent) = when {
    next.ordinal < current.ordinal -> "Collapse panel"
    next == Detent.Full -> "Expand panel fully"
    else -> "Show details"
}

private val HANDLE = 30.dp
private val SheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
private val SnapSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 420f)
/** Critically damped and quick enough to land with the page slide, so height never trails content. */
private val HeightSpring = spring<Float>(dampingRatio = 1f, stiffness = 900f)

/**
 * A bottom sheet with three content-sized detents. Pages slide in and out as the [stack] changes.
 * Dragging inside a page first moves the sheet, then scrolls the page, the same hand-off people know
 * from other map apps. The insets the map should keep clear are reported through [onInset] only once
 * the sheet settles, so the camera is not nudged on every frame.
 */
@Composable
fun MapSheet(
    controller: SheetController,
    stack: List<Route>,
    detent: Detent,
    onDetent: (Detent) -> Unit,
    onInset: (Int) -> Unit,
    topLimitPx: Int,
    modifier: Modifier = Modifier,
    side: Boolean = false,
    metersPerPixel: () -> Double? = { null },
    onMeasure: () -> Unit = {},
    content: @Composable ColumnScope.(Route) -> Unit,
) {
    val density = LocalDensity.current
    val navPx = WindowInsets.navigationBars.getBottom(density)
    val drag = controller.drag
    BoxWithConstraints(modifier.fillMaxSize()) {
        val h = constraints.maxHeight
        controller.containerPx = h
        var peekRaw by remember { mutableIntStateOf(with(density) { 96.dp.roundToPx() }) }
        var contentRaw by remember { mutableIntStateOf(0) }
        // The page the measurements belong to; until a new page reports, the sheet holds still.
        var measured by remember { mutableStateOf<Route?>(null) }
        val chrome = with(density) { (HANDLE + 6.dp).roundToPx() } + navPx
        val slop = with(density) { 24.dp.toPx() }
        val peekH = min(peekRaw + chrome, h - topLimitPx)
        // Keep a stable results viewport while typing. With a short list the old content-sized
        // sheet put the only result behind the keyboard and jumped on every letter.
        val ime = WindowInsets.ime
        val typing by remember(ime, density, navPx) { derivedStateOf { ime.getBottom(density) > navPx } }
        val searching = stack.last() == Route.Home || stack.last() == Route.FindPoint || stack.last() is Route.Lookup || stack.last() is Route.EditPlace || stack.last() is Route.Yours
        val fitH = if (typing && searching) h - topLimitPx else min(contentRaw + chrome, h - topLimitPx)
        // The side panel has its own column. On a short landscape phone a
        // half-screen stop can fit just the title, with every row out of reach.
        val halfVisible = if (side) maxOf(h / 2, with(density) { 420.dp.roundToPx() }) else (h * 0.5f).roundToInt()
        val heights = buildMap {
            put(Detent.Peek, peekH)
            val half = min(halfVisible, fitH)
            if (half > peekH + slop) put(Detent.Half, half)
            if (fitH > maxOf(half, peekH) + slop) put(Detent.Full, fitH)
        }
        val wanted = coerce(detent, heights.keys)

        // Anchors are always the true heights, so a drag never fights an animation. When a new page
        // moves them, the sheet's logical position jumps and a decaying visual offset hides the jump.
        val fresh = measured == stack.last()
        var anchorsSettled by remember { mutableStateOf(false) }
        val anchors = remember(heights, h) { DraggableAnchors { heights.forEach { (d, v) -> d at (h - v).toFloat() } } }
        LaunchedEffect(anchors, fresh) {
            if (!fresh && drag.anchors.size > 0) return@LaunchedEffect
            anchorsSettled = false
            val before = controller.top
            val target = if (drag.anchors.size == 0 || drag.settledValue == drag.targetValue) wanted else drag.targetValue
            drag.updateAnchors(anchors, target)
            controller.page = measured
            val after = drag.offset.takeUnless { it.isNaN() } ?: return@LaunchedEffect
            controller.correction.snapTo(before - after)
            controller.correction.animateTo(0f, HeightSpring)
            anchorsSettled = true
        }
        // A requested detent (page default, search focus) animates there; a user's settle is already there.
        LaunchedEffect(wanted, fresh) {
            if (fresh && drag.anchors.hasPositionFor(wanted) && drag.targetValue != wanted) drag.animateTo(wanted, SnapSpring)
        }

        val report by rememberUpdatedState(onDetent)
        val requested by rememberUpdatedState(detent)
        val available by rememberUpdatedState(heights.keys)
        // A settle onto the fallback for a detent that isn't measured yet is not a user's choice.
        LaunchedEffect(drag) {
            snapshotFlow { drag.settledValue }.drop(1).collect { d ->
                if (requested in available || d != coerce(requested, available)) report(d)
            }
        }
        val settled = drag.settledValue
        val settledH = heights[settled] ?: peekH
        val reportInset by rememberUpdatedState(onInset)
        LaunchedEffect(settledH, fresh) {
            if (!fresh) return@LaunchedEffect
            snapshotFlow {
                val atAnchor = abs(controller.top - drag.anchors.positionOf(drag.settledValue)) < 0.5f
                if (anchorsSettled && !drag.isAnimationRunning && atAnchor) settledH else null
            }.filterNotNull().collect { reportInset(it) }
        }

        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val fling: suspend (Float) -> Unit = { v -> drag.animateTo(target(drag, v, with(density) { 600.dp.toPx() }), SnapSpring) }
        val connection = remember(drag) { sheetScrollConnection(drag, fling) }
        val lists = rememberSaveableStateHolder()
        val route = stack.last()
        val current by rememberUpdatedState(route)

        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().height(with(density) { (h - topLimitPx).toDp() })
                .offset {
                    // Lift short forms as the keyboard slides in. Leave the actual
                    // anchors and map insets alone so naming an image or offline
                    // area cannot change the geography about to be saved.
                    val top = controller.top.roundToInt()
                    val cover = ime.getBottom(density) - navPx
                    val clear = (h - contentRaw - chrome - cover).coerceAtLeast(topLimitPx)
                    IntOffset(0, if (cover > 0 && !searching) min(top, clear) else top)
                }
                .shadow(18.dp, SheetShape, ambientColor = Alidade.Ink.copy(alpha = 0.25f), spotColor = Alidade.Ink.copy(alpha = 0.25f))
                .background(Alidade.Sheet, SheetShape)
                .nestedScroll(connection)
                .anchoredDraggable(drag, Orientation.Vertical, flingBehavior = AnchoredDraggableDefaults.flingBehavior(drag, animationSpec = SnapSpring))
                .semantics { isTraversalGroup = true; traversalIndex = -1f }
                .testTag("plate"),
        ) {
            // The ruler is the handle: drag it to move the sheet, tap it to start measuring.
            val measure by rememberUpdatedState(onMeasure)
            Box(
                Modifier.fillMaxWidth().height(HANDLE).testTag("grab")
                    .pointerInput(Unit) { detectTapGestures { measure() } }
                    // A finger's tap measures, but TalkBack's double-tap does what the handle says: move the sheet.
                    .semantics {
                        val label = grabLabel(wanted, next(wanted, anchors))
                        // Enter the open page first, then its handle, then the map tools.
                        traversalIndex = 1f
                        contentDescription = "Panel handle"
                        stateDescription = when (wanted) { Detent.Peek -> "Summary"; Detent.Half -> "Details"; Detent.Full -> "Full height" }
                        onClick(label) { scope.launch { drag.animateTo(next(wanted, anchors), SnapSpring) }; true }
                        customActions = listOf(CustomAccessibilityAction("Measure distance") { measure(); true })
                    },
            ) {
                RulerEdge(metersPerPixel, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
            AnimatedContent(
                targetState = route to stack.size,
                contentKey = { it.first },
                transitionSpec = {
                    val forward = targetState.second >= initialState.second
                    val dir = if (forward) 1 else -1
                    (slideInHorizontally(tween(320, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) { dir * it / 4 } +
                        fadeIn(tween(220, delayMillis = 60))) togetherWith
                        (slideOutHorizontally(tween(260)) { -dir * it / 8 } + fadeOut(tween(140)))
                },
                modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
                label = "page",
            ) { (r, _) ->
                val bottom = with(density) { navPx.toDp() } + 14.dp
                val size = remember { PageSize() }
                val page = Modifier.fillMaxWidth()
                    .onSizeChanged { size.height = it.height; if (r == current) { contentRaw = it.height; measured = r } }
                    .padding(horizontal = 16.dp)
                LaunchedEffect(r == current) {
                    if (r != current || size.height == 0) return@LaunchedEffect
                    if (size.peek > 0) peekRaw = size.peek
                    contentRaw = size.height
                    measured = r
                }
                CompositionLocalProvider(LocalPeek provides { px -> size.peek = px; if (r == current) peekRaw = px }) {
                    if (r is Route.Yours || r == Route.Plan) {
                        // LazyColumn must see finite constraints. Keep a Library list's scroll
                        // position when a detail page covers it and the user navigates back.
                        Column(Modifier.fillMaxSize().imePadding().padding(bottom = bottom)) {
                            if (r is Route.Yours) lists.SaveableStateProvider(r.kind.name) {
                                Column(page) { content(r) }
                            } else Column(page) { content(r) }
                        }
                    } else {
                        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).testTag("sheet")) {
                            Column(page) { content(r) }
                            Spacer(Modifier.height(bottom))
                        }
                    }
                }
            }
        }
        // Content scrolled under the gesture bar fades out instead of being sliced by it.
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().height(with(density) { navPx.toDp() } + 10.dp)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Alidade.Sheet.copy(alpha = 0f), Alidade.Sheet, Alidade.Sheet))),
        )
    }
}

private fun coerce(d: Detent, available: Set<Detent>): Detent = when {
    d in available -> d
    d == Detent.Full && Detent.Half in available -> Detent.Half
    else -> Detent.Peek
}

private fun next(d: Detent, a: DraggableAnchors<Detent>): Detent = when (d) {
    Detent.Peek -> if (a.hasPositionFor(Detent.Half)) Detent.Half else if (a.hasPositionFor(Detent.Full)) Detent.Full else Detent.Peek
    Detent.Half -> if (a.hasPositionFor(Detent.Full)) Detent.Full else Detent.Peek
    Detent.Full -> Detent.Peek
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

    override suspend fun onPreFling(available: Velocity): Velocity {
        val at = drag.offset
        return if (available.y < 0 && !at.isNaN() && at > drag.anchors.minPosition()) { fling(available.y); available } else Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        fling(available.y)
        return available
    }
}
