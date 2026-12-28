package nz.bushline.app.watch

/** Something to say to the watch. What is to be done once the watch has it comes [then]. */
internal class WatchMessage(val type: Int, val body: ByteArray, private val then: (WatchMessage) -> Unit) {
    fun taken() = then(this)

    companion object {
        /** That a request of [type] is not answered, and why (pebble/docs/formats.md, "Messages"). */
        fun sorry(type: Int, why: Int, then: (WatchMessage) -> Unit) = WatchMessage(WatchLink.TELL_SORRY, byteArrayOf(type.toByte(), why.toByte()), then)

        /** It takes too long, and may be there when it is asked for again. */
        const val NO_ANSWER = 0
        const val NO_WAY = 4
        const val GONE = 5
        const val ON_PHONE = 8
    }
}

/**
 * One thing that a watch and this phone speak of, for as long as the watch app is open. [WatchLink] asks each in turn what
 * there is to say, and sends it. What takes time is done apart, and the link is woken when it is ready, so that no topic
 * waits for the work of another.
 */
internal interface WatchTopic {
    /** READY's bits for what this phone answers of it now, or null while it cannot tell. */
    val answers: Int?

    /** Whether the watch waits for something that is still being made. */
    val busy: Boolean

    /** READY has just been said. */
    fun greeted() = Unit

    /** A message of the watch, of whatever type. */
    fun heard(type: Int, body: ByteArray)

    /** What to say next, the same until the watch has taken it, or null for nothing now. */
    fun next(): WatchMessage?

    /** The watch app has gone, or come anew. */
    fun closed() = Unit
}
