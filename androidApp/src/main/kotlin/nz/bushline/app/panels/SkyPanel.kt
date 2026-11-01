package nz.bushline.app.panels

import android.content.Context
import android.location.LocationManager
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.shared.format.Units
import kotlin.math.roundToInt

/** GNSS surface: real satellite status from Android's GnssStatus, only while asked for and visible. */
@Composable
fun ColumnScope.SkyPanel(state: ShellState, expanded: Boolean, actions: ShellActions, live: LiveUi) {
    val context = LocalContext.current
    val hardware = remember { gnssHardware(context) }
    val loc = live.location
    val snap = loc.gnss
    val stale = snap != null && live.now != null && !snap.isFresh(live.now)
    val title = when {
        !state.skyLive -> "Live satellites off"
        loc.access != LocationAccess.PRECISE -> "Precise location needed"
        loc.source == LocationSourceState.PROVIDER_DISABLED -> "Location is off"
        loc.source == LocationSourceState.HARDWARE_UNAVAILABLE -> "No GNSS receiver"
        !loc.diagnosticsAvailable && loc.source == LocationSourceState.REQUESTING -> "Satellite status unavailable"
        snap == null -> "Waiting for satellites…"
        stale -> "Satellite status is stale"
        else -> "${snap.usedCount} used · ${snap.visibleCount} reported"
    }
    CardHead(eyebrow = "Satellites · GNSS", title = title)
    Text(LiveText.position(live).description, style = Type.body)
    ActionRow {
        when {
            !state.skyLive || loc.access != LocationAccess.PRECISE -> if (live.locationBlocked && loc.access != LocationAccess.PRECISE)
                ActionButton("Open app settings", Icons.Info, onClick = actions.live.openAppSettings, primary = true)
            else ActionButton(if (loc.access == LocationAccess.APPROXIMATE) "Allow precise location" else "Show live satellites", Icons.Sky,
                onClick = actions.live.showSatellites, primary = true)
            loc.source == LocationSourceState.PROVIDER_DISABLED ->
                ActionButton("Location settings", Icons.Info, onClick = actions.live.openLocationSettings, primary = true)
            else -> ActionButton("Stop", Icons.Close, onClick = { actions.update { it.copy(skyLive = false) } })
        }
    }
    if (!expanded) return
    if (state.skyLive && snap != null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SkyPlot(snap, stale) }
        Text("Filled: used in the fix. Larger: stronger signal (C/N0). ${if (stale) "Dimmed: no recent status." else ""}", style = Type.small)
        Section("By constellation")
        snap.satellites.groupBy { it.constellation }.toSortedMap().forEach { (name, sats) ->
            val cn0 = sats.mapNotNull { it.cn0DbHz }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
            Fact(constellationName(name),
                "${sats.count { it.usedInFix }} used of ${sats.size}" + (cn0?.let { " · median ${it.roundToInt()} dB-Hz" } ?: ""))
        }
        Section("Satellites")
        snap.satellites.sortedWith(compareByDescending<nz.bushline.shared.tracking.SatelliteSnapshot> { it.usedInFix }
            .thenByDescending { it.cn0DbHz ?: -1.0 }).forEach { s ->
            Fact("${s.constellation.take(3)} ${s.svid}" + if (s.usedInFix) " · used" else "",
                listOf(s.elevationDegrees?.let { "elev ${it.roundToInt()}°" }, s.azimuthDegrees?.let { "az ${Units.degrees(it)}" },
                    s.cn0DbHz?.let { "${Units.fixed(it, 1)} dB-Hz" }, s.carrierFrequencyHz?.let { "${Units.fixed(it / 1e6, 2)} MHz" })
                    .filterNotNull().joinToString(" · ").ifEmpty { "No position or signal reported" })
        }
    }
    Section("This device")
    Fact("GNSS hardware", hardware.first ?: "Not reported by the device")
    Fact("Hardware year", hardware.second?.toString() ?: "Not reported by the device")
    Fact("Location permission", when (loc.access) {
        LocationAccess.PRECISE -> "Precise, while using the app"
        LocationAccess.APPROXIMATE -> "Approximate only"
        LocationAccess.NONE -> if (live.locationBlocked) "Denied" else "Not granted"
    })
    Note("Reported means listed in the latest satellite status, not every satellite above the horizon. Android gives no DOP, " +
        "so accuracy is the receiver's own 68% estimate. Satellites are read only while this tab is open.")
}

private fun constellationName(c: String) = when (c) {
    "GALILEO" -> "Galileo"; "BEIDOU" -> "BeiDou"; "IRNSS" -> "NavIC"; "UNKNOWN" -> "Unknown"; else -> c
}

private fun gnssHardware(context: Context): Pair<String?, Int?> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null to null
    val lm = context.getSystemService(LocationManager::class.java) ?: return null to null
    return lm.gnssHardwareModelName to lm.gnssYearOfHardware.takeIf { it > 0 }
}
