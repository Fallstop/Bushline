package nz.bushline.app.watch

import kotlinx.coroutines.flow.StateFlow

/** The routes and walks of this phone's Library, for a watch to list and follow, and to add to. */
interface WatchLibrary {
    /** Whether all of it has been read. It stays false if it cannot be. */
    val ready: StateFlow<Boolean>

    /** Saved routes and finished walks, the newest first. */
    suspend fun rows(): List<WatchRow>

    /** [from] is one of those that [RouteTopic] names. */
    suspend fun route(from: Int, id: Int): WalkRoute

    /** What this Library is told apart from others by, once it has a number. */
    val number: Int?

    /** Gives it a number that it keeps, unless it has one or there is no room for that. */
    suspend fun count()

    /** Whether it has that one, or had it until the user deleted it. */
    suspend fun has(gift: Gift): Boolean

    /** Adds what [bytes] hold, and comes back once it is safely on the disk. */
    suspend fun take(gift: Gift, bytes: ByteArray): Taken
}

/** A walk or a route that the phone script has over, as LINE offers it (pebble/docs/formats.md, "Messages"). */
data class Gift(val id: Int, val kind: Int, val bytes: Int, val crc: Int) {
    companion object {
        const val WALK = 0
        const val ROUTE = 1
    }
}

/** What became of a [Gift]. [NEVER]: nothing can be made of it, now or later. [LATER]: not now, or not by this version. */
enum class Taken { YES, NEVER, LATER }
