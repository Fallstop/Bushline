package nz.bushline.app.photos

import android.view.accessibility.AccessibilityManager
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.saket.telephoto.ExperimentalTelephotoApi
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import nz.bushline.app.panels.LocalPhotos

private enum class Phase { Opening, Open, Closing }

/**
 * Material's emphasised curves. Opening leaves the thumbnail fast and settles gently; closing keeps the
 * speed a let-go drag already has, rather than pausing where the finger left the photo.
 */
private val Settle = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val Leave = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Corner of the strip's thumbnails, which the photo's corners grow from and shrink back to. */
internal val THUMB_CORNER = 10.dp

/**
 * Photos full screen, edge to edge. The tapped thumbnail grows into the photo; Close, Back or a drag up or
 * down sends the photo in front back to its own thumbnail. Pinch, double tap and pan zoom ([PhotoPage]);
 * a sideways swipe at the fitted size, or at a zoomed photo's edge, moves to the next. One tap hides or
 * shows the counter, Close and the credit, and the system bars with them.
 */
@OptIn(ExperimentalTelephotoApi::class)
@Composable
internal fun PhotoViewer(state: PhotoViewerState, showing: PhotoViewerState.Showing) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val photos = showing.photos
    val look = remember { PhotoLook.current }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val loader = LocalPhotos.current
    val pager = rememberPagerState(showing.start) { photos.size }
    val zooms = remember { mutableStateMapOf<Int, ZoomableState>() }
    var phase by remember { mutableStateOf(Phase.Opening) }
    val flight = remember { Animatable(0f) }
    var from by remember { mutableStateOf(Rect.Zero) }
    var fromAlpha by remember { mutableFloatStateOf(1f) }
    val drag = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    var back by remember { mutableFloatStateOf(0f) }
    var backEdge by remember { mutableStateOf(BackEventCompat.EDGE_LEFT) }
    var chrome by remember { mutableStateOf(true) }
    var credit by remember { mutableStateOf(false) }
    val reader = rememberTouchExploration()

    val viewport = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
    val corner = with(density) { THUMB_CORNER.toPx() }
    val shift = with(density) { 24.dp.toPx() }
    val closeAt = maxOf(with(density) { 96.dp.toPx() }, viewport.height * 0.12f)
    val fling = with(density) { 1_000.dp.toPx() }
    val scaleNow = { (1f - 0.25f * PhotoMaths.dragFraction(drag.value, viewport.height)) * (1f - 0.1f * back) }
    val shiftNow = { drag.value + Offset((if (backEdge == BackEventCompat.EDGE_LEFT) 1f else -1f) * shift * back, 0f) }
    val backdropNow = { (1f - 0.9f * PhotoMaths.dragFraction(drag.value, viewport.height)) * (1f - 0.35f * back) }

    LaunchedEffect(Unit) {
        flight.animateTo(1f, tween(320, easing = Settle))
        phase = Phase.Open
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { state.current = it; credit = false; showing.door?.follow(it) }
    }
    // A photo swiped away is back at its fitted size when swiped to again, as in a gallery.
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { p -> zooms.forEach { (i, z) -> if (i != p) z.resetZoom(withAnimation = false) } }
    }

    val close: () -> Unit = close@{
        if (phase != Phase.Open) return@close
        val z = zooms[pager.currentPage]
        val shown = z?.let { with(it.coordinateSystem) { contentBounds(clipToViewport = false).rectIn(CoordinateSpace.Viewport) } }
            ?.takeIf { !it.isEmpty } ?: PhotoMaths.fit(shapeOf(photos[pager.currentPage]), viewport)
        from = PhotoMaths.transform(shown, viewport.center, scaleNow(), shiftNow())
        fromAlpha = backdropNow()
        credit = false
        phase = Phase.Closing
        scope.launch {
            flight.snapTo(1f)
            drag.snapTo(Offset.Zero)
            back = 0f
            flight.animateTo(0f, tween(300, easing = Leave))
            state.close()
        }
    }
    val closeNow by rememberUpdatedState(close)

    BackHandler(enabled = phase != Phase.Open) {}
    PredictiveBackHandler(enabled = phase == Phase.Open && !credit) { events ->
        try {
            events.collect { e -> back = e.progress; backEdge = e.swipeEdge }
            closeNow()
        } catch (e: CancellationException) {
            scope.launch { animate(back, 0f) { v, _ -> back = v } }
            throw e
        }
    }
    BackHandler(enabled = credit) { credit = false }
    SystemBars(look, shown = phase != Phase.Open || chrome || reader, restore = phase == Phase.Closing)

    Spacer(Modifier.fillMaxSize().graphicsLayer {
        alpha = when (phase) { Phase.Opening -> flight.value; Phase.Closing -> fromAlpha * flight.value; Phase.Open -> backdropNow() }
    }.background(look.backdrop))

    val canDrag = { phase == Phase.Open && !credit && !pager.isScrollInProgress && (zooms[pager.currentPage]?.zoomFraction ?: 0f) <= 0.01f }
    HorizontalPager(
        pager,
        Modifier.fillMaxSize()
            .dismissDrag(canDrag, onDrag = { d -> scope.launch { drag.snapTo(d) } }, onEnd = { d, vy ->
                if (PhotoMaths.closes(d, vy, closeAt, fling)) closeNow()
                else scope.launch { drag.animateTo(Offset.Zero, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) }
            })
            .graphicsLayer {
                alpha = if (phase == Phase.Open) 1f else 0f
                val s = scaleNow(); scaleX = s; scaleY = s
                val t = shiftNow(); translationX = t.x; translationY = t.y
            },
        pageSpacing = 16.dp, beyondViewportPageCount = 1, userScrollEnabled = phase == Phase.Open,
    ) { page ->
        val zoom = rememberPhotoZoom()
        DisposableEffect(zoom) { zooms[page] = zoom; onDispose { zooms.remove(page) } }
        val p = photos[page]
        val actions = listOfNotNull(
            if (page > 0) CustomAccessibilityAction("Previous photo") { scope.launch { pager.animateScrollToPage(page - 1) }; true } else null,
            if (page < photos.lastIndex) CustomAccessibilityAction("Next photo") { scope.launch { pager.animateScrollToPage(page + 1) }; true } else null,
        )
        PhotoPage(p, look, zoom, p.alt ?: p.title ?: "Photo ${page + 1}", actions) { credit = false; if (!reader) chrome = !chrome }
    }

    // The photo on its way between thumbnail and screen: drawn, not laid out, so each frame only redraws.
    if (phase != Phase.Open) Spacer(Modifier.fillMaxSize().drawBehind {
        val index = if (phase == Phase.Opening) showing.start else pager.currentPage
        val p = photos[index]
        val open = if (phase == Phase.Opening) PhotoMaths.fit(shapeOf(p), viewport) else from
        val thumb = showing.door?.bounds(index)?.let { ThumbBounds(it.tile.translate(-state.origin), it.visible.translate(-state.origin)) }
            ?.takeIf { !it.visible.isEmpty }
        val t = flight.value
        val (image, clip, radius, alpha) = if (thumb != null) {
            Frame(lerp(PhotoMaths.cover(shapeOf(p), thumb.tile), open, t), lerp(thumb.visible, open.intersect(viewport), t), lerp(corner, 0f, t), 1f)
        } else {
            val r = PhotoMaths.transform(open, open.center, lerp(0.92f, 1f, t), Offset.Zero)
            Frame(r, r, 0f, t)
        }
        if (clip.isEmpty) return@drawBehind
        val bitmap = loader.best(p)?.asImageBitmap()
        clipPath(Path().apply { addRoundRect(RoundRect(clip, CornerRadius(radius))) }) {
            if (bitmap != null) photo(bitmap, image, alpha) else drawRect(look.empty, image.topLeft, image.size, alpha = alpha)
        }
    })

    PhotoChrome(
        look, visible = phase == Phase.Open && (chrome || reader) && !credit,
        fade = { if (phase != Phase.Open) 0f else (1f - 6f * PhotoMaths.dragFraction(drag.value, viewport.height) - 5f * back).coerceIn(0f, 1f) },
        index = pager.currentPage, count = photos.size, credit = photos[pager.currentPage].attribution,
        onCredit = { credit = true }, onClose = closeNow,
    )
    FullCredit(look, phase == Phase.Open && credit, photos[pager.currentPage])
}

private data class Frame(val image: Rect, val clip: Rect, val radius: Float, val alpha: Float)

/**
 * A drag that starts up or down and then follows the finger any way, for closing. It only starts when
 * [allowed]: at the fitted size, with no swipe between photos under way. Zoom and pan see touches first
 * and keep them, so a pinch never turns into a drag.
 */
private fun Modifier.dismissDrag(allowed: () -> Boolean, onDrag: (Offset) -> Unit, onEnd: (Offset, Float) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!allowed()) return@awaitEachGesture
        var total = Offset.Zero
        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
        val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, over -> change.consume(); total = Offset(0f, over) }
            ?: return@awaitEachGesture
        if (!allowed()) return@awaitEachGesture
        onDrag(total)
        val ended = drag(start.id) { change ->
            total += change.positionChange()
            velocity.addPosition(change.uptimeMillis, change.position)
            change.consume()
            onDrag(total)
        }
        onEnd(total, if (ended) velocity.calculateVelocity().y else 0f)
    }
}

/**
 * The system bars over the viewer: light or dark to suit [look], hidden with the chrome (a swipe from the
 * edge shows them for a moment), and as they were once the viewer starts to close.
 */
@Composable
private fun SystemBars(look: PhotoLook, shown: Boolean, restore: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val bars = remember(window) { WindowCompat.getInsetsController(window, view) }
    val before = remember(bars) { bars.isAppearanceLightStatusBars to bars.isAppearanceLightNavigationBars }
    DisposableEffect(bars) {
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.isAppearanceLightStatusBars = before.first; bars.isAppearanceLightNavigationBars = before.second
        }
    }
    LaunchedEffect(shown, restore) {
        bars.isAppearanceLightStatusBars = if (restore) before.first else look.lightBars
        bars.isAppearanceLightNavigationBars = if (restore) before.second else look.lightBars
        if (shown) bars.show(WindowInsetsCompat.Type.systemBars()) else bars.hide(WindowInsetsCompat.Type.systemBars())
    }
}

/** Whether TalkBack or another touch-exploring reader is on; the chrome then stays, so Close is always there. */
@Composable
private fun rememberTouchExploration(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var on by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
