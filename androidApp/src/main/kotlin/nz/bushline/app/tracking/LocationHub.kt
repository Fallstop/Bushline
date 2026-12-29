package nz.bushline.app.tracking

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import nz.bushline.shared.tracking.FixPolicy
import nz.bushline.shared.tracking.FixRejection
import nz.bushline.shared.tracking.GnssSnapshot
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.TrackingClock

/** What the user has granted. Approximate-only cannot drive the precise GNSS source. */
enum class LocationAccess { PRECISE, APPROXIMATE, NONE }

/** Who currently needs location. GNSS diagnostics are only registered while the Sky view asks. */
enum class LocationDemand { MAP, SKY, RECORDING }

data class LiveLocation(
    val access: LocationAccess = LocationAccess.NONE,
    val source: LocationSourceState = LocationSourceState.STOPPED,
    /** Latest fix fit to display; mock, stale, future and other-boot fixes never appear here. */
    val fix: PositionFix? = null,
    val rejection: FixRejection? = null,
    val gnss: GnssSnapshot? = null,
    val diagnosticsAvailable: Boolean = false,
    val demands: Set<LocationDemand> = emptySet(),
    val clockUnavailable: Boolean = false,
) {
    val wanted get() = demands.isNotEmpty()

    /** Whether nothing has changed since [last] but the reading of the same place, as while one rests. */
    fun onlyLater(last: LiveLocation) = copy(fix = last.fix?.takeIf { it.point == fix?.point } ?: fix) == last

    /** With [fix] as the latest. While one rests the dot stays where it is, but how accurate that is can change. */
    fun at(fix: PositionFix, rejection: FixRejection?): LiveLocation {
        val still = this.fix?.let(fix::restingAt) ?: fix
        return copy(fix = fix.copy(latitude = still.latitude, longitude = still.longitude), rejection = rejection)
    }
}

/**
 * The process's single [AndroidLocationSource], shared by the map marker, the Sky view and the
 * recording service. Runs on the main looper. It registers only while someone needs location
 * and the user granted precise access, with the reviewed 5 s request intent.
 */
class LocationHub(
    private val context: Context,
    private val clockFactory: () -> TrackingClock,
    private val displayPolicy: FixPolicy = FixPolicy(),
) {
    private val _live = MutableStateFlow(LiveLocation())
    val live: StateFlow<LiveLocation> = _live.asStateFlow()
    private val demands = mutableSetOf<LocationDemand>()
    private var preciseMap = false
    private var source: AndroidLocationSource? = null
    private var running: LocationRequestIntent? = null
    private var clock: TrackingClock? = null
    private var recordingSink: ((PositionFix) -> Unit)? = null
    private var listeningForProviders = false
    private val providers = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = apply(force = true)
    }

    fun setDemand(d: LocationDemand, on: Boolean) {
        if (if (on) demands.add(d) else demands.remove(d)) apply()
    }

    /** A moving map needs outdoor accuracy. Once the user pans, keep the dot on balanced power. */
    fun setMapDemand(on: Boolean, centred: Boolean) {
        val changed = if (on) demands.add(LocationDemand.MAP) else demands.remove(LocationDemand.MAP)
        val precise = on && centred
        if (!changed && preciseMap == precise) return
        preciseMap = precise
        apply()
    }

    /** Raw fixes go to the recorder, which applies its own reviewed policy and callback token. */
    fun setRecordingSink(sink: ((PositionFix) -> Unit)?) { recordingSink = sink }

    /** Call after a permission result or when returning to the app: grants change outside our control. */
    fun refreshAccess() = apply(force = true)

    private fun access(): LocationAccess = when {
        granted(Manifest.permission.ACCESS_FINE_LOCATION) -> LocationAccess.PRECISE
        granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> LocationAccess.APPROXIMATE
        else -> LocationAccess.NONE
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    private fun apply(force: Boolean = false) {
        val access = access()
        _live.update { it.copy(access = access, demands = demands.toSet()) }
        val wanted = demands.isNotEmpty() && access == LocationAccess.PRECISE
        listenForProviders(demands.isNotEmpty())
        if (!wanted) { stopSource(); return }
        val gnss = LocationDemand.RECORDING in demands || LocationDemand.SKY in demands
        val intent = LocationRequestIntent(diagnostics = LocationDemand.SKY in demands,
            gnssOnly = gnss, preciseMap = preciseMap && !gnss)
        val src = source ?: create() ?: return
        if (force || running != intent || src.state != LocationSourceState.REQUESTING) {
            running = intent
            src.start(intent)
            _live.update { it.copy(diagnosticsAvailable = src.diagnosticsAvailable) }
        }
    }

    private fun create(): AndroidLocationSource? {
        val c = clock ?: runCatching { clockFactory() }.getOrNull()?.also { clock = it }
        val manager = context.getSystemService(LocationManager::class.java)
        if (c == null || manager == null) {
            _live.update { it.copy(clockUnavailable = c == null, source = LocationSourceState.HARDWARE_UNAVAILABLE) }
            return null
        }
        return AndroidLocationSource(context, manager, c, ::onFix, ::onGnss, ::onState).also { source = it }
    }

    private fun stopSource() {
        if (running == null) return
        running = null
        source?.stop()
        _live.update { it.copy(fix = null, rejection = null, gnss = null, diagnosticsAvailable = false) }
    }

    private fun onFix(fix: PositionFix) {
        val c = clock ?: return
        val rejection = displayPolicy.reject(fix, c.now(), _live.value.fix)
        // Imprecise or accuracy-less fixes still show, with their uncertainty; untrustworthy ones do not.
        val shown = rejection == null || rejection == FixRejection.POOR_ACCURACY || rejection == FixRejection.MISSING_ACCURACY
        _live.update { if (shown) it.at(fix, rejection) else it.copy(rejection = rejection) }
        recordingSink?.invoke(fix)
    }

    private fun onGnss(snapshot: GnssSnapshot?) = _live.update { it.copy(gnss = snapshot) }

    private fun onState(state: LocationSourceState) = _live.update { it.copy(source = state) }

    private fun listenForProviders(on: Boolean) {
        if (on == listeningForProviders) return
        listeningForProviders = on
        if (on) ContextCompat.registerReceiver(context, providers, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        else runCatching { context.unregisterReceiver(providers) }
    }

    /** Boot-elapsed now for freshness checks, available even before any location request. */
    fun now() = (clock ?: runCatching { clockFactory() }.getOrNull()?.also { clock = it })?.now()
}
