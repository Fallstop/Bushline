package nz.bushline.app.photos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.clearAndSetSemantics
import nz.bushline.shared.doc.GuidePhoto

/** Where a thumbnail is on screen: the whole tile, and the part of it not clipped by what holds it. */
data class ThumbBounds(val tile: Rect, val visible: Rect)

/**
 * What opened the viewer: the strip of thumbnails the photos grow from and shrink back to. Its bounds are read
 * while drawing, so a strip that scrolls under the viewer is followed. Null bounds mean the thumbnail is out
 * of sight, and the photo then fades where it is.
 */
interface PhotoDoor {
    fun bounds(index: Int): ThumbBounds?
    /** Bring thumbnail [index] into view, so the photo can go back to it. */
    fun follow(index: Int)
}

/** The photos being looked at: which, where they came from, and the one in front. */
@Stable
class PhotoViewerState {
    class Showing(val photos: List<GuidePhoto>, val start: Int, val door: PhotoDoor?)

    var showing by mutableStateOf<Showing?>(null)
        private set
    /** The photo in front, which its thumbnail leaves room for. */
    var current by mutableIntStateOf(0)
    /** Where the viewer sits in the window, so thumbnail bounds in window terms can be drawn in its own. */
    internal var origin = Offset.Zero

    fun open(photos: List<GuidePhoto>, start: Int, door: PhotoDoor?) {
        if (photos.isEmpty()) return
        current = start.coerceIn(0, photos.lastIndex)
        showing = Showing(photos, current, door)
    }

    fun close() { showing = null }

    /** Whether [photos] is open with [index] in front, so its thumbnail can stand aside. */
    fun isShowing(photos: List<GuidePhoto>, index: Int): Boolean = showing?.photos === photos && current == index
}

/** The app's photo viewer; null in previews and tests, where a thumbnail then opens nothing. */
val LocalPhotoViewer = staticCompositionLocalOf<PhotoViewerState?> { null }

/**
 * Hosts the full-screen photo viewer over [content], in the same window, so a photo can grow out of its
 * thumbnail and the rest of the app is hidden from TalkBack while it is open.
 */
@Composable
fun PhotoViewerHost(content: @Composable () -> Unit) {
    val state = remember { PhotoViewerState() }
    CompositionLocalProvider(LocalPhotoViewer provides state) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { state.origin = it.positionInWindow() }) {
            Box(Modifier.fillMaxSize().then(if (state.showing != null) Modifier.clearAndSetSemantics {} else Modifier)) { content() }
            state.showing?.let { key(it) { PhotoViewer(state, it) } }
        }
    }
}
