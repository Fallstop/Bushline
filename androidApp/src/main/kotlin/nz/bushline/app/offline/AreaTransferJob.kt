package nz.bushline.app.offline

import android.app.Notification
import android.annotation.SuppressLint
import android.os.Build
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import nz.bushline.app.BushlineApplication
import nz.bushline.app.MainActivity
import nz.bushline.app.R
import nz.bushline.shared.format.Units

/** One resumable transfer job; Android 14+ exempts user-initiated transfers from ordinary job limits. */
class AreaJobs(private val context: Context) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    /**
     * False when Android refused, e.g. because the app is not visible to the user. [replace] swaps a
     * job still waiting out a failure backoff for one that can start now; only call it when the job
     * is not running in this process, since scheduling the same ID stops a running one.
     */
    fun ensure(estimatedBytes: Long, replace: Boolean, unmetered: Boolean): Boolean {
        val pending = scheduler.getPendingJob(JOB_ID)
        if (!replace && pending != null && unmetered == (pending.requiredNetwork
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true)) return true
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, AreaTransferJob::class.java))
            .apply { if (Build.VERSION.SDK_INT >= 34) setUserInitiated(true) }
            .setRequiredNetworkType(if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setEstimatedNetworkBytes(estimatedBytes.coerceAtLeast(0), 0)
            // ObjectTransfer checkpoints every MiB; a large area need not fit one ordinary job window.
            .apply { if (Build.VERSION.SDK_INT == 33 && estimatedBytes > 0) setMinimumNetworkChunkBytes(minOf(estimatedBytes, 1024L * 1024)) }
            .build()
        return try { scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS } catch (e: RuntimeException) {
            Log.w("AreaJobs", "User-initiated job refused", e)
            false
        }
    }

    fun cancelWaiting() {
        if (scheduler.getPendingJob(JOB_ID) != null) scheduler.cancel(JOB_ID)
    }

    companion object { const val JOB_ID = 4201 }
}

/**
 * Android 14+ uses a user-initiated transfer; Android 13 uses a regular network-constrained job.
 * The latter can be time-sliced by Android: detach pauses durably and rescheduling resumes it.
 */
class AreaTransferJob : JobService() {
    // Transfer callbacks run on workers; a stopped job must not repost its legacy notification.
    private var host: TransferHost? = null

    @Synchronized
    override fun onStartJob(params: JobParameters): Boolean {
        val offline = (application as BushlineApplication).graph.offline
        channel(this)
        showProgress(params, "Preparing download", 0, 0)
        val h = object : TransferHost {
            override fun progress(title: String, done: Long, total: Long) {
                synchronized(this@AreaTransferJob) {
                    if (host !== this) return
                    showProgress(params, title, done, total)
                    if (Build.VERSION.SDK_INT >= 34) updateTransferredNetworkBytes(params, done, 0)
                }
            }
            override fun finish(reschedule: Boolean) {
                synchronized(this@AreaTransferJob) {
                    if (host !== this) return
                    host = null
                    clearLegacyNotification()
                    jobFinished(params, reschedule)
                }
            }
        }
        host = h
        offline.attach(h)
        return true
    }

    @Synchronized
    override fun onStopJob(params: JobParameters): Boolean {
        val user = params.stopReason == JobParameters.STOP_REASON_USER
        host?.let { h -> (application as BushlineApplication).graph.offline.let { if (user) it.stoppedByUser(h) else it.detach(h) } }
        host = null
        clearLegacyNotification()
        return !user
    }

    // Ordinary jobs do not require notification permission. If it is denied, downloads remain visible in-app.
    @SuppressLint("MissingPermission")
    private fun showProgress(params: JobParameters, title: String, done: Long, total: Long) {
        val note = notification(this, title, done, total)
        if (Build.VERSION.SDK_INT >= 34) {
            setNotification(params, NOTIFICATION_ID, note, JOB_END_NOTIFICATION_POLICY_REMOVE)
        } else {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, note)
        }
    }

    private fun clearLegacyNotification() {
        if (Build.VERSION.SDK_INT < 34) getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    companion object {
        private const val CHANNEL = "area-downloads"
        private const val NOTIFICATION_ID = 4202

        fun channel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Offline map downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of offline areas being downloaded"
            })

        fun notification(context: Context, title: String, done: Long, total: Long): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val pause = PendingIntent.getBroadcast(context, 1, Intent(context, PauseReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
            val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(title)
                .setContentText(if (total > 0) "${Units.bytes(done)} of ${Units.bytes(total)}" else "Checking files")
                .setProgress(100, percent, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Pause", pause).build())
                .build()
        }
    }
}

/** The notification's Pause: stops the queue; Resume is on the Offline maps page. */
class PauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as BushlineApplication).graph.offline.pauseAll()
    }
}
