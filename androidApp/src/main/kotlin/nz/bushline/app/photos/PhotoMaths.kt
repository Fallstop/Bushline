package nz.bushline.app.photos

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The sums behind the photo viewer: where a photo sits, how far it zooms, how big to decode it, when a drag closes it. */
object PhotoMaths {
    /** A photo of [photo]'s shape, as large as fits inside [box], centred. */
    fun fit(photo: Size, box: Rect): Rect {
        if (photo.isEmpty() || box.isEmpty) return box
        val s = min(box.width / photo.width, box.height / photo.height)
        return Rect(Offset(box.center.x - photo.width * s / 2, box.center.y - photo.height * s / 2), Size(photo.width * s, photo.height * s))
    }

    /** A photo of [photo]'s shape, scaled to cover [box] and centred, as a cropped thumbnail draws it. */
    fun cover(photo: Size, box: Rect): Rect {
        if (photo.isEmpty() || box.isEmpty) return box
        val s = max(box.width / photo.width, box.height / photo.height)
        return Rect(Offset(box.center.x - photo.width * s / 2, box.center.y - photo.height * s / 2), Size(photo.width * s, photo.height * s))
    }

    /** [r] scaled by [scale] about [pivot], then moved by [by]: what a graphics layer does to it. */
    fun transform(r: Rect, pivot: Offset, scale: Float, by: Offset): Rect =
        Rect((r.left - pivot.x) * scale + pivot.x + by.x, (r.top - pivot.y) * scale + pivot.y + by.y,
            (r.right - pivot.x) * scale + pivot.x + by.x, (r.bottom - pivot.y) * scale + pivot.y + by.y)

    /**
     * Zoom limits in screen pixels per photo pixel, given the scale at which the photo fits the screen ([fit]).
     * The most is three screen pixels to one photo pixel, or two and a half times the fitted size if that is more,
     * so a photo already enlarged to fit can still be looked into. A double tap goes to two and a half times
     * the fitted size, and never short of the photo's own pixels.
     */
    data class Zoom(val max: Float, val doubleTap: Float)

    fun zoom(fit: Float): Zoom {
        val most = max(3f, fit * 2.5f)
        return Zoom(most, min(most, max(1f, fit * 2.5f)))
    }

    /**
     * The width to decode a [w] × [h] photo at for full-screen viewing: its own width, unless four bytes a pixel
     * would pass [budget] bytes; then the largest width that keeps under it. Never wider than the photo.
     */
    fun decodeWidth(w: Int, h: Int, budget: Long): Int {
        if (w <= 0 || h <= 0) return 1
        if (w.toLong() * h * 4 <= budget) return w
        val s = sqrt(budget / (w.toDouble() * h * 4))
        return (w * s).toInt().coerceIn(1, w)
    }

    /** How far a drag of [drag] px has gone towards closing, 0 to 1, against a screen [height] px tall. */
    fun dragFraction(drag: Offset, height: Float): Float = if (height <= 0f) 0f else (abs(drag.y) / (height * 0.5f)).coerceIn(0f, 1f)

    /**
     * Whether letting go of a drag of [drag] px, moving at [velocityY] px/s, closes the photo: past [distance] px,
     * or flung at least [fling] px/s the way it was dragged. A fling back towards the middle keeps it open.
     */
    fun closes(drag: Offset, velocityY: Float, distance: Float, fling: Float): Boolean {
        val back = drag.y != 0f && velocityY != 0f && (drag.y > 0) != (velocityY > 0)
        if (back && abs(velocityY) > fling / 2) return false
        return abs(drag.y) > distance || (abs(velocityY) > fling && !back)
    }
}
