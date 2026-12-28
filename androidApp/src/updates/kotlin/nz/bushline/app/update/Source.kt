package nz.bushline.app.update

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import nz.bushline.app.BuildConfig
import nz.bushline.app.tileapi.NetStatus
import okhttp3.OkHttpClient
import java.io.File

/** Null in a debug or benchmark build: their keys are not the releases', so none could go over them. */
fun appUpdates(app: Context, scope: CoroutineScope, net: Flow<NetStatus>, walking: () -> Boolean): AppUpdates? {
    if (BuildConfig.BUILD_TYPE != "release") return null
    // HTTPS only: GitHub sends a download on to another of its hosts, but never to plain HTTP.
    val http by lazy { OkHttpClient.Builder().followSslRedirects(false).build() }
    val updater = Updater(
        BuildConfig.VERSION_CODE, StoredMemory(app), GitHubReleases({ http }), UpdateFiles(File(app.noBackupFilesDir, "update"), { http }),
        PackageUpdates(app), scope, Dispatchers.IO, net, walking, UpdateNotification(app)::ready,
        log = { what, e -> Log.w("Updates", what, e) },
    )
    ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = updater.proceed()
    })
    return updater
}

private class StoredMemory(app: Context) : UpdateMemory {
    private val prefs by lazy { app.getSharedPreferences("updates", Context.MODE_PRIVATE) }
    override var automatic
        get() = prefs.getBoolean("automatic", true)
        set(on) = prefs.edit { putBoolean("automatic", on) }
    override var checkedAt
        get() = prefs.getLong("checkedAt", -1).takeIf { it >= 0 }
        set(at) = prefs.edit { putLong("checkedAt", at ?: -1) }
    override var release
        get() = prefs.getString("release", null)?.split('\n')?.takeIf { it.size == 7 }?.let {
            AppRelease(it[0], it[1].toInt(), it[2].toInt(), it[3], it[4].toLong(), it[5], it[6])
        }
        set(r) = prefs.edit { putString("release", r?.run { listOf(version, build, code, url, bytes, sha256, page).joinToString("\n") }) }
    override var announced
        get() = prefs.getInt("announced", 0)
        set(code) = prefs.edit { putInt("announced", code) }
    override var refused
        get() = prefs.getInt("refused", 0)
        set(code) = prefs.edit { putInt("refused", code) }
}
