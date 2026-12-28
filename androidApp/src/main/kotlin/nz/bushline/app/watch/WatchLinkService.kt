package nz.bushline.app.watch

import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import nz.bushline.app.BushlineApplication
import nz.bushline.app.Perf
import java.util.UUID

/**
 * The Pebble app binds this while the Bushline watch app is open, and starts this process for it if it must. It takes
 * calls from no other app: PebbleKit checks who calls. All that is decided is in [WatchLink].
 */
class WatchLinkService : BasePebbleListenerService() {
    /** One call at a time, and not on the main thread, which has the rest of the app to start. */
    override val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val graph get() = (application as BushlineApplication).graph
    private val host by lazy { graph.watch }
    private val sender = lazy { DefaultPebbleSender(this) }
    private val links = HashMap<WatchIdentifier, WatchLink>()

    override fun onBind(intent: Intent?): IBinder? {
        say("bound ${sinceStart()} ms after the process started")
        return super.onBind(intent)
    }

    override fun onAppOpened(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID != WATCH_APP) return
        link(watch).opened()
        host.base.tryAgain()
    }

    override fun onAppClosed(watchappUUID: UUID, watch: WatchIdentifier) {
        if (watchappUUID == WATCH_APP) link(watch).closed()
    }

    /** The watch counts whichever answer comes first, this one or the phone script's, so it is never a refusal. */
    override suspend fun onMessageReceived(watchappUUID: UUID, data: PebbleDictionary, watch: WatchIdentifier): ReceiveResult {
        if (watchappUUID != WATCH_APP) return ReceiveResult.Nack
        val body = (data[KEY_BODY] as? PebbleDictionaryItem.Bytes)?.value ?: ByteArray(0)
        link(watch).heard(data.number(KEY_TYPE) ?: 0, body, data.number(KEY_ROOM))
        return ReceiveResult.Ack
    }

    override fun onDestroy() {
        coroutineScope.cancel()
        // It throws if the Pebble app had gone before it was reached.
        if (sender.isInitialized()) runCatching { sender.value.close() }
        super.onDestroy()
    }

    private fun link(watch: WatchIdentifier) = links.getOrPut(watch) {
        WatchLink(coroutineScope, host.tiles, host.worker, host::allowed, ::sinceStart, ::say, graph.watchWalk, graph.watchLibrary, host.parts, host.show) { type, body -> send(watch, type, body) }
    }

    private suspend fun send(watch: WatchIdentifier, type: Int, body: ByteArray): Sent {
        val message = mapOf(KEY_TYPE to PebbleDictionaryItem.UInt8(type), KEY_BODY to PebbleDictionaryItem.Bytes(body))
        val result = try {
            // It does not end with the link: cancelled while it looks for the Pebble app, PebbleKit never binds to it again.
            coroutineScope.async { sender.value.sendDataToPebble(WATCH_APP, message, listOf(watch)) }.await()?.get(watch)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // A fault of the other app must not end a recording in this one.
            Log.w(TAG, "Cannot reach the Pebble app", e)
            null
        }
        if (result == TransmissionResult.Success) return Sent.TAKEN
        say("a message of ${body.size} bytes was not taken: $result")
        return if (result == TransmissionResult.FailedNoPermissions) Sent.REFUSED else Sent.FAILED
    }

    private fun sinceStart() = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
    private fun say(line: String) { if (Perf.logging) Log.d(TAG, line) }

    companion object {
        internal const val TAG = "Watch"
        /** As in pebble/app/pebble.json, where the keys are named too. */
        internal val WATCH_APP: UUID = UUID.fromString("6c1a7a52-3b0e-4c39-8f0e-3f8f5b7d2a40")
        private const val KEY_TYPE = 10000u
        private const val KEY_BODY = 10001u
        private const val KEY_ROOM = 10002u

        /** Numbers come in whatever size the Pebble app read them as. */
        private fun PebbleDictionary.number(key: UInt): Int? = when (val item = get(key)) {
            is PebbleDictionaryItem.UInt8 -> item.value.toInt()
            is PebbleDictionaryItem.UInt16 -> item.value.toInt()
            is PebbleDictionaryItem.UInt32 -> item.value.toInt()
            is PebbleDictionaryItem.Int8 -> item.value.toInt()
            is PebbleDictionaryItem.Int16 -> item.value.toInt()
            is PebbleDictionaryItem.Int32 -> item.value
            else -> null
        }
    }
}
