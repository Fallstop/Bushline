package nz.bushline.app.tracking

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import nz.bushline.shared.tracking.*

/**
 * [gnssOnly] keeps to the GPS provider, as recording and satellite views need. Otherwise the fused
 * provider answers too, so the map can show where you are indoors within a second or two.
 */
data class LocationRequestIntent(val intervalMillis: Long = 5_000, val minDistanceMetres: Float = 3f,
                                 val diagnostics: Boolean = false, val gnssOnly: Boolean = true,
                                 val preciseMap: Boolean = false) {
    init { require(intervalMillis > 0 && minDistanceMetres.isFinite() && minDistanceMetres >= 0) }
}
enum class LocationSourceState { STOPPED, REQUESTING, PERMISSION_REQUIRED, HARDWARE_UNAVAILABLE, PROVIDER_DISABLED, ERROR }

/** All methods and callbacks use the supplied looper; no threads, service, or permission UI are created. */
class AndroidLocationSource(
    private val context: Context,
    private val manager: LocationManager,
    private val clock: TrackingClock,
    private val onFix: (PositionFix) -> Unit,
    private val onGnss: (GnssSnapshot?) -> Unit,
    private val onState: (LocationSourceState) -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    var state = LocationSourceState.STOPPED
        private set
    var diagnosticsAvailable = false
        private set
    private var generation = 0L
    private var listener: LocationListener? = null
    private var gnss: GnssStatus.Callback? = null

    @Suppress("MissingPermission")
    fun start(intent: LocationRequestIntent = LocationRequestIntent()) {
        checkThread()
        stop()
        if (state == LocationSourceState.ERROR) return
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            publish(LocationSourceState.PERMISSION_REQUIRED); return
        }
        try {
            if (LocationManager.GPS_PROVIDER !in manager.allProviders) {
                publish(LocationSourceState.HARDWARE_UNAVAILABLE); return
            }
            if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                publish(LocationSourceState.PROVIDER_DISABLED); return
            }
            val provider = if (!intent.gnssOnly && LocationManager.FUSED_PROVIDER in manager.allProviders &&
                manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
            val token = generation
            val callbacks = object : LocationListener {
                override fun onLocationChanged(location: Location) = guarded(token) {
                    LocationMapping.map(location, clock.now().bootId)?.let(onFix)
                }
                override fun onProviderDisabled(provider: String) = guarded(token) {
                    fail(LocationSourceState.PROVIDER_DISABLED)
                }
                override fun onProviderEnabled(provider: String) = Unit
                @Deprecated("Legacy callback")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            listener = callbacks
            val quality = if (provider == LocationManager.GPS_PROVIDER || intent.preciseMap)
                LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
            val request = LocationRequest.Builder(intent.intervalMillis).setQuality(quality)
                .setMinUpdateDistanceMeters(intent.minDistanceMetres).build()
            manager.requestLocationUpdates(provider, request, { command -> handler.post(command) }, callbacks)
            // A recent position is shown at once; the display policy drops it if it is too old.
            if (provider == LocationManager.FUSED_PROVIDER) manager.getLastKnownLocation(provider)?.let { last ->
                handler.post { guarded(token) { LocationMapping.map(last, clock.now().bootId)?.let(onFix) } }
            }
            if (intent.diagnostics) {
                val callback = object : GnssStatus.Callback() {
                    override fun onSatelliteStatusChanged(status: GnssStatus) = guarded(token) {
                        onGnss(LocationMapping.satellites(status, clock.now()))
                    }
                    override fun onStopped() = guarded(token) { onGnss(null) }
                }
                gnss = callback
                diagnosticsAvailable = manager.registerGnssStatusCallback(callback, handler)
                if (!diagnosticsAvailable) { manager.unregisterGnssStatusCallback(callback); gnss = null }
            }
            publish(LocationSourceState.REQUESTING)
        } catch (_: SecurityException) { fail(LocationSourceState.PERMISSION_REQUIRED) }
        catch (_: RuntimeException) { fail(LocationSourceState.ERROR) }
    }

    fun stop() {
        checkThread()
        generation++
        var failed = false
        listener?.let {
            try { manager.removeUpdates(it); listener = null } catch (_: RuntimeException) { failed = true }
        }
        gnss?.let {
            try { manager.unregisterGnssStatusCallback(it); gnss = null } catch (_: RuntimeException) { failed = true }
        }
        diagnosticsAvailable = false
        onGnss(null)
        publish(if (failed) LocationSourceState.ERROR else LocationSourceState.STOPPED)
    }
    private fun guarded(token: Long, action: () -> Unit) {
        if (token != generation || listener == null) return
        try { action() }
        catch (_: SecurityException) { fail(LocationSourceState.PERMISSION_REQUIRED) }
        catch (_: RuntimeException) { fail(LocationSourceState.ERROR) }
    }
    private fun fail(value: LocationSourceState) { stop(); publish(value) }
    private fun publish(value: LocationSourceState) { state = value; onState(value) }
    private fun checkThread() { check(Looper.myLooper() == handler.looper) }
}
