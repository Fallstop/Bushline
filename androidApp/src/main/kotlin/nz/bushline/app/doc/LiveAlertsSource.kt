package nz.bushline.app.doc

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.shared.doc.DocAlertFiles
import nz.bushline.shared.doc.LiveAlerts
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * DOC's alerts served live at `/v1/live/doc-alerts.json`, outside releases (live-alerts contract), and the
 * last good copy kept under [dir] for offline. A copy replaces the kept one only after it parses, and no
 * failure (offline, a 404 from a server without the route, a bad body) clears what is shown: the
 * release's alerts stay in use whenever there is no newer live copy ([preferred]).
 * Synchronous IO API: call off the main thread.
 */
class LiveAlertsSource(
    private val dir: File,
    private val origin: String?,
    private val http: () -> OkHttpClient,
    /** Time since boot, so a phone clock set back never stalls the refresh. */
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val disk: DurableFiles = DurableFiles(),
) {
    enum class Outcome { Updated, Unchanged, Absent, Failed, Skipped }

    private val state = MutableStateFlow<LiveAlerts?>(null)
    val alerts: StateFlow<LiveAlerts?> = state.asStateFlow()
    private val body get() = File(dir, "doc-alerts.json")
    private val tag get() = File(dir, "doc-alerts.etag")
    private var etag: String? = null
    /** When the server last answered, with any status; a network failure leaves it, so a network return tries again. */
    private var answered = Long.MIN_VALUE

    /** Reads the kept copy, if any and still readable; a copy fetched meanwhile is never replaced by it. */
    @Synchronized fun loadKept() {
        if (state.value != null || !body.isFile) return
        try {
            state.value = DocAlertFiles.live(body.boundedBytes(LIMIT))
            etag = tag.takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }
        } catch (e: Exception) {
            Log.w(TAG, "Kept live alerts unreadable: ${e.message}")
        }
    }

    /** Asks the server for newer alerts, unless it answered in the last [EVERY_MILLIS]. */
    @Synchronized fun refresh(): Outcome {
        val base = origin ?: return Outcome.Skipped
        val now = clock()
        if (answered != Long.MIN_VALUE && now - answered < EVERY_MILLIS) return Outcome.Skipped
        return try {
            val request = Request.Builder().url(base + PATH)
                .apply { etag?.takeIf { state.value != null }?.let { header("If-None-Match", it) } }.build()
            http().newCall(request).execute().use { r ->
                // Any answer counts, a 503 or a body that will not parse included: asking again at once would not change it.
                answered = now
                when (r.code) {
                    304 -> Outcome.Unchanged
                    404 -> Outcome.Absent
                    200 -> {
                        val bytes = r.body?.byteStream()?.use { it.readNBytes(LIMIT + 1) } ?: return Outcome.Failed
                        require(bytes.size <= LIMIT) { "Live alerts larger than $LIMIT bytes" }
                        val parsed = DocAlertFiles.live(bytes)
                        dir.mkdirs()
                        disk.write(body, bytes)
                        val newTag = r.header("ETag")
                        if (newTag != null) disk.write(tag, newTag.toByteArray()) else disk.delete(tag)
                        etag = newTag
                        state.value = parsed
                        Outcome.Updated
                    }
                    else -> Outcome.Failed
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Live alerts not fetched: ${e.message}")
            Outcome.Failed
        }
    }

    companion object {
        const val PATH = "/v1/live/doc-alerts.json"
        const val EVERY_MILLIS = 15 * 60 * 1000L
        private const val LIMIT = 4 * 1024 * 1024
        private const val TAG = "LiveAlerts"

        /** [release] with [live]'s alerts when the live copy was checked more recently than the release's alerts. */
        fun preferred(release: DocGuide, live: LiveAlerts?): DocGuide {
            live ?: return release
            val liveAt = AlertAge.instant(live.checkedAt) ?: return release
            val releaseAt = AlertAge.instant(release.alertsAsOf)
            return if (releaseAt == null || liveAt.isAfter(releaseAt)) release.withLive(live) else release
        }
    }
}
