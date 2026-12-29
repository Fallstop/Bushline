package nz.bushline.app.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import nz.bushline.app.MainActivity
import nz.bushline.app.R
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.SessionState

/** The ongoing recording notification. Its text comes from the same [RecordingUi] the follow strip shows. */
class RecordingNotification(private val context: Context) {
    private val words = NotificationWords()
    private val power = context.getSystemService(PowerManager::class.java)

    init {
        val channel = NotificationChannel(CHANNEL, "Track recording", NotificationManager.IMPORTANCE_LOW)
            .apply { description = "Shown while Bushline records a walk" }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    fun starting(): Notification = build("Starting recording", "Finding your position", paused = false)

    fun update(ui: RecordingUi, now: ClockReading?) {
        val text = words.next(ui, now) { power?.isInteractive != false } ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // A walk with no route shows its time running; the system ticks it, so the words alone decide re-posting.
        val since = ui.started?.wallTimeMillis?.takeIf { !ui.following && ui.state == SessionState.ACTIVE }
        NotificationManagerCompat.from(context).notify(ID, build(text.first, text.second, ui.state == SessionState.PAUSED, since))
    }

    private fun build(title: String, text: String, paused: Boolean, since: Long? = null): Notification {
        val open = PendingIntent.getActivity(context, 0, android.content.Intent(context, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val toggle = if (paused) TrackingService.ACTION_RESUME else TrackingService.ACTION_PAUSE
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (since != null) setWhen(since).setShowWhen(true).setUsesChronometer(true) }
            .addAction(0, if (paused) "Resume" else "Pause", service(toggle, 1))
            .addAction(0, "End", service(TrackingService.ACTION_STOP, 2))
            .build()
    }

    private fun service(action: String, code: Int) =
        PendingIntent.getService(context, code, TrackingService.intent(context, action), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val ID = 41
        const val CHANNEL = "recording"
    }
}

/**
 * Says when the notification is worth posting again: each post is work for the whole system. The words must have
 * changed, and with the screen off, where nobody reads the distance, the status too.
 */
internal class NotificationWords {
    private var posted: Pair<String, String>? = null
    private var status: Pair<String, String>? = null

    fun next(ui: RecordingUi, now: ClockReading?, screenOn: () -> Boolean): Pair<String, String>? {
        val text = FollowText.notification(ui, now)
        val current = text.first to FollowText.state(ui, now)
        if (text == posted || (current == status && !screenOn())) return null
        posted = text
        status = current
        return text
    }
}
