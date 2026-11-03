package nz.bushline.app.offline

import android.app.Notification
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

/** Schedules the one user-initiated data transfer job that carries every area download. */
class AreaJobs(private val context: Context) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    /**
     * False when Android refused, e.g. because the app is not visible to the user. [replace] swaps a
     * job still waiting out a failure backoff for one that can start now; only call it when the job
     * is not running in this process, since scheduling the same ID stops a running one.
     */
    fun ensure(estimatedBytes: Long, replace: Boolean = false): Boolean {
        if (!replace && scheduler.getPendingJob(JOB_ID) != null) return true
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, AreaTransferJob::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setEstimatedNetworkBytes(estimatedBytes.coerceAtLeast(0), 0)
            .build()
        return try { scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS } catch (e: RuntimeException) {
            Log.w("AreaJobs", "User-initiated job refused", e)
            false
        }
    }

    companion object { const val JOB_ID = 4201 }
}

/**
 * Android 16's mechanism for long, user-started downloads: it keeps running with the app in the
 * background, shows in the task manager, and is stopped (then rescheduled) when the network goes.
 */
class AreaTransferJob : JobService() {
    private var host: TransferHost? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val offline = (application as BushlineApplication).graph.offline
        channel(this)
        setNotification(params, NOTIFICATION_ID, notification(this, "Preparing download", 0, 0), JOB_END_NOTIFICATION_POLICY_REMOVE)
        val h = object : TransferHost {
            override fun progress(title: String, done: Long, total: Long) {
                setNotification(params, NOTIFICATION_ID, notification(this@AreaTransferJob, title, done, total), JOB_END_NOTIFICATION_POLICY_REMOVE)
                updateTransferredNetworkBytes(params, done, 0)
            }
            override fun finish(reschedule: Boolean) = jobFinished(params, reschedule)
        }
        host = h
        offline.attach(h)
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val user = params.stopReason == JobParameters.STOP_REASON_USER
        host?.let { h -> (application as BushlineApplication).graph.offline.let { if (user) it.stoppedByUser(h) else it.detach(h) } }
        host = null
        return !user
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
