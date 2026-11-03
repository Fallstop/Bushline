package nz.bushline.app

import android.os.SystemClock
import android.os.Trace
import android.util.Log

/**
 * Named spans for profiling: always a trace section, and a timing line in logcat only after
 * `adb shell setprop log.tag.BushlinePerf DEBUG`, so measuring a build needs no code change.
 */
object Perf {
    const val TAG = "BushlinePerf"

    val logging: Boolean get() = Log.isLoggable(TAG, Log.DEBUG)

    inline fun <T> span(name: String, block: () -> T): T {
        val log = logging
        val start = if (log) SystemClock.elapsedRealtimeNanos() else 0L
        Trace.beginSection(name)
        try {
            return block()
        } finally {
            Trace.endSection()
            if (log) Log.d(TAG, "%s %.2f ms".format(name, (SystemClock.elapsedRealtimeNanos() - start) / 1e6))
        }
    }

    /** Uptime of the last tap's touch-up, so tap-to-screen latency can be logged where the result lands. */
    @Volatile var tapUp = 0L

    fun sinceTap(name: String) {
        if (logging && tapUp > 0) Log.d(TAG, "%s %d ms after touch-up".format(name, SystemClock.uptimeMillis() - tapUp))
    }

    /** A point in time, as milliseconds since the process started, for startup milestones. */
    fun mark(name: String) {
        if (logging) Log.d(TAG, "%s at %d ms after process start".format(name, SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()))
    }
}
