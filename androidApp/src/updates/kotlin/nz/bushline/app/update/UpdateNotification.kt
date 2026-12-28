package nz.bushline.app.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import nz.bushline.app.BuildConfig
import nz.bushline.app.MainActivity
import nz.bushline.app.R

/** Quiet notes on an update: that one is ready, and, as installing ends the app, that it is done. */
internal class UpdateNotification(private val app: Context) {
    fun ready(release: AppRelease) = show("Bushline ${release.name} ready", "Tap to install.", MainActivity.ACTION_UPDATES)

    fun done() = show("Updated to Bushline ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD})", "Tap to open Bushline.", Intent.ACTION_MAIN)

    private fun show(title: String, text: String, action: String) {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, ID, Intent(app, MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        NotificationManagerCompat.from(app).notify(ID, NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build())
    }

    private companion object {
        const val ID = 43
        const val CHANNEL = "updates"
    }
}

class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Also sent after an update by hand, which its user has seen.
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName)
            UpdateNotification(context.applicationContext).done()
    }
}
