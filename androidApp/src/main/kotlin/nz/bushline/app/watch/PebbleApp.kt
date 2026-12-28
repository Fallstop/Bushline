package nz.bushline.app.watch

import android.content.Context
import android.content.Intent
import android.util.Log
import io.rebble.pebblekit2.client.DefaultPebbleAndroidAppPicker
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.TransmissionResult
import kotlinx.coroutines.CancellationException

/** Opens the Pebble app this phone's watch is paired with, or null if it is no longer there. */
internal suspend fun pebbleApp(context: Context): Intent? =
    DefaultPebbleAndroidAppPicker.getInstance(context).getCurrentlySelectedApp()?.let(context.packageManager::getLaunchIntentForPackage)

/** Opens Bushline on all watches that are connected. [Sent.TAKEN] if one of them may be opening it. */
internal suspend fun openWatchApp(context: Context): Sent {
    val sender = DefaultPebbleSender(context)
    val became = try {
        sender.startAppOnTheWatch(WatchLinkService.WATCH_APP)?.values.orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w(WatchLinkService.TAG, "Cannot reach the Pebble app", e)
        emptyList()
    } finally {
        // It throws if the Pebble app had gone before it was reached.
        runCatching { sender.close() }
    }
    return when {
        // A watch that did not say in time that it has opened it can still do so.
        became.any { it == TransmissionResult.Success || it == TransmissionResult.FailedTimeout } -> Sent.TAKEN
        TransmissionResult.FailedNoPermissions in became -> Sent.REFUSED
        else -> Sent.FAILED
    }
}
