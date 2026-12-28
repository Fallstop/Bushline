package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.watch.WatchLink.Companion.ASK_LIST

/** LIST: "Routes and walks", which is this phone's Library. Only the last question is answered. */
internal class ListTopic(
    private val visit: CoroutineScope,
    private val library: WatchLibrary,
    private val room: () -> Int,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val wake: (news: Boolean) -> Unit,
) : WatchTopic {
    private var making: Job? = null
    private var answer: WatchMessage? = null

    override val answers get() = if (library.ready.value) 1 shl BITS + YOURS else 0
    override val busy get() = making?.isActive == true

    override fun heard(type: Int, body: ByteArray) {
        if (type != ASK_LIST or WatchLink.APP || body.firstOrNull()?.toInt() != YOURS) return
        making?.cancel()
        answer = null
        val began = clock()
        making = visit.launch {
            // It can be asked before READY has named it, for the watch remembers the last visit.
            val rows = withTimeoutOrNull(PATIENCE_MS) { library.ready.first { it }; library.rows() }
            answer = (if (rows == null) WatchMessage.sorry(ASK_LIST, WatchMessage.GONE, ::given) else WatchMessage(WatchLink.TELL_LIST, fitting(rows), ::given))
                .also { log("LIST: ${it.body.size} bytes, made in ${clock() - began} ms") }
            wake(false)
        }
    }

    override fun next() = answer

    private fun given(it: WatchMessage) { if (answer === it) answer = null }

    private fun fitting(rows: List<WatchRow>): ByteArray {
        var body = byteArrayOf(YOURS.toByte())
        for (row in rows.take(MOST)) {
            val bytes = row.bytes()
            if (body.size + bytes.size > room()) break
            body += bytes
        }
        return body
    }

    companion object {
        /** As many as the watch keeps. */
        const val MOST = 30
        private const val YOURS = 2
        private const val PATIENCE_MS = 5_500L
        /** Each kind of list has a bit of its own in READY, from this one on. */
        private const val BITS = 16
    }
}
