package nz.bushline.app.map

import android.content.Context
import android.graphics.PointF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import nz.bushline.app.Perf

/**
 * Taps while placing route points. MapLibre reports a click only after Android's double-tap timeout
 * (300 ms) passes with no second tap, and a second tap inside it either zooms or cancels the first, so
 * quick taps were lost. While [enabled], this reports every tap on touch-up instead. It watches the
 * MapView's touches without consuming them, so pans and pinches are untouched.
 */
internal class QuickTaps(context: Context) : View.OnTouchListener {
    @Volatile var enabled = false
    var onPoint: (PointF) -> Unit = {}
    private var lastHandled = 0L
    private val window = ViewConfiguration.getDoubleTapTimeout() + 200L

    // A plain OnGestureListener, so the detector does no double-tap matching of its own.
    private val detector = GestureDetector(context, object : GestureDetector.OnGestureListener {
        override fun onDown(e: MotionEvent) = true
        override fun onShowPress(e: MotionEvent) = Unit
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            Perf.tapUp = e.eventTime
            if (enabled) { lastHandled = e.eventTime; onPoint(PointF(e.x, e.y)) }
            return false
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float) = false
        override fun onLongPress(e: MotionEvent) = Unit
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float) = false
    })

    // This is an observer. Calling performClick here would duplicate a
    // gesture already handled by MapLibre. MapHost exposes the equivalent
    // action at the map centre on the overlay's accessible Compose node.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun observe(view: View) = view.setOnTouchListener(this)

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, e: MotionEvent): Boolean { detector.onTouchEvent(e); return false }

    /** MapLibre's own late click for a tap already handled here, even if planning ended meanwhile. */
    fun handledJustNow() = SystemClock.uptimeMillis() - lastHandled < window
}
