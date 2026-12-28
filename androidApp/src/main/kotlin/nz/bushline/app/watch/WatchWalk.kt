package nz.bushline.app.watch

import kotlinx.coroutines.flow.Flow

/** The walk that this phone records, as PHONE says it (pebble/docs/formats.md, "Messages"). [started] and [route] are ids, or 0. */
data class WalkNow(val state: Int, val follows: Boolean, val started: Int, val metres: Int, val route: Int) {
    val underWay get() = state == RECORDING || state == PAUSED

    /** Whether no more than the distance has changed since [last]. */
    fun only(last: WalkNow?) = last != null && copy(metres = last.metres) == last

    fun bytes(): ByteArray = WatchLink.bytes(14).put(state.toByte()).put(if (follows) 1 else 0).putInt(started).putInt(metres).putInt(route).array()

    companion object {
        const val NONE = 0
        const val RECORDING = 1
        const val PAUSED = 2
        /** It stopped by itself, and only this phone's own screen can carry on. */
        const val STOPPED = 3
    }
}

/** A line to follow, or why there is none, as SORRY says it. */
sealed interface WalkRoute {
    class Found(val blob: ByteArray) : WalkRoute
    class None(val why: Int) : WalkRoute
}

/** The walk that this phone records, for a watch to show and to steer. */
interface WatchWalk {
    /** Null until this phone has looked for a walk that it was stopped in the middle of. */
    fun now(): WalkNow?

    /** Whenever [now] may have changed. */
    val changes: Flow<Unit>

    /**
     * Brings the walk that began at [started] to [what] the watch asks for, and comes back once it is so, or after a few
     * seconds. False if that can only be done on this phone.
     */
    suspend fun steer(what: Int, started: Int): Boolean

    suspend fun route(from: Int, id: Int): WalkRoute
}
