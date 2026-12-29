package nz.bushline.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PackageInfoFlags
import android.content.pm.Signature
import android.util.Log
import nz.bushline.app.BushlineApplication
import java.io.File
import java.io.IOException

/** Updates through Android's package installer, which checks the signature again and asks the user. */
internal class PackageUpdates(private val app: Context) : UpdateInstaller {
    private val packages = app.packageManager
    private val flags = PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())

    override fun problem(file: File, release: AppRelease): UpdateProblem? {
        val update = packages.getPackageArchiveInfo(file.path, flags) ?: return UpdateProblem.File
        if (update.packageName != app.packageName || update.longVersionCode != release.code.toLong()) return UpdateProblem.File
        val own = packages.getPackageInfo(app.packageName, flags).signingInfo?.apkContentsSigners.orEmpty()
        // After a change of keys the update still names the older ones in its history.
        val theirs = update.signingInfo?.run { apkContentsSigners.orEmpty().toSet<Signature>() + signingCertificateHistory.orEmpty() }.orEmpty()
        return if (own.isNotEmpty() && theirs.containsAll(own.toList())) null else UpdateProblem.Signature
    }

    override fun install(file: File) {
        val installer = packages.packageInstaller
        // One that the user has not answered would keep its copy of the file.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        // Android looks for room for this size first, and has no other reason to fail here.
        val id = try { installer.createSession(params) } catch (_: IOException) { throw UpdateFiles.NoSpace() }
        try {
            installer.openSession(id).use { session ->
                session.openWrite("bushline.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Mutable, as Android writes its answer into it.
                val answer = PendingIntent.getBroadcast(app, id, Intent(app, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(answer.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e as? IOException ?: IOException(e)
        }
    }
}

/** What Android says of the installation: a question for the user first, then an answer only if nothing was installed. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val question = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
            context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (status == PackageInstaller.STATUS_SUCCESS) return
        Log.w("Updates", "Not installed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        val updater = (context.applicationContext as BushlineApplication).graph.updates as? Updater
        updater?.notInstalled(when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> null
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateProblem.Space
            else -> UpdateProblem.Install
        })
    }
}
