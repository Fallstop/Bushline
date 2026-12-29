package nz.bushline.app.panels

import android.content.Context
import android.location.LocationManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.shell.LiveText
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.ShellState
import nz.bushline.app.shell.YOUR_POSITION
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.app.tracking.TrueNorth
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.SessionState

/**
 * Where you are and how much to trust it. Satellite status is read only while this page is on top,
 * from Android's GnssStatus. Headings are true, corrected with the declination shown here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.PositionPage(state: ShellState, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val context = LocalContext.current
    val hardware = remember { gnssHardware(context) }
    val loc = live.location
    val snap = loc.gnss
    val stale = snap != null && live.now != null && !snap.isFresh(live.now)
    val position = LiveText.position(live)
    val here = loc.fix?.point
    val heading = TrueNorth.of(live.compass.reading, here ?: state.camera?.target)
    PeekArea {
        Header("Your position", position.description, nav)
        when {
            loc.access != LocationAccess.PRECISE -> ActionRow {
                if (live.locationBlocked) ActionButton("Open app settings", Icons.Info, onClick = actions.live.openAppSettings, primary = true)
                else ActionButton(if (loc.access == LocationAccess.APPROXIMATE) "Allow precise location" else "Turn on location", Icons.Locate,
                    onClick = actions.live.showSatellites, primary = true)
            }
            loc.source == LocationSourceState.PROVIDER_DISABLED -> ActionRow {
                ActionButton("Location settings", Icons.Info, onClick = actions.live.openLocationSettings, primary = true)
            }
            else -> Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Readout("Accuracy", position.value, Modifier.weight(1f), alert = position.alert)
                Readout("Satellites", snap?.let { "${it.usedCount}/${it.visibleCount}" } ?: "…", Modifier.weight(1f), alert = stale)
                Readout("Heading", heading?.let { Units.degrees(it.degrees) + if (it.reliable) "" else "?" } ?: "…", Modifier.weight(1f),
                    alert = heading?.reliable == false)
            }
        }
    }
    // Recording starts here as well as from Home: this is where people check the GPS before setting off.
    if (loc.access == LocationAccess.PRECISE && live.recording.let { it == null || it.state == SessionState.STOPPED }) ActionRow {
        ActionButton("Record a walk", Icons.Walk, onClick = actions.live.recordWalk, modifier = Modifier.testTag("position-record"))
    }
    val fix = loc.fix
    if (fix != null && live.isFresh(fix)) PointActions("My position", fix.point, actions, point = YOUR_POSITION) {
        newPlace("Where I was, ${Formats.time(System.currentTimeMillis())}", fix.point)
    }
    if (fix != null) {
        Section("Here")
        if (fix.point in Nztm.mapRegion) Fact("NZTM grid", grid(fix.point))
        Fact("Lat, lon", Units.latLon(fix.latitude, fix.longitude))
        Fact("GPS height", fix.altitude?.takeIf { it.datum == HeightDatum.WGS84_ELLIPSOID }?.let { h ->
            "${Units.number(h.metres)} m. GPS measures from the ellipsoid, not sea level, so this can be tens of metres out"
        } ?: "Not reported")
        Fact("Moving", fix.bearingDegreesTrue?.let { "${Units.degrees(it)} true" } ?: "Shown once you're moving")
    }
    heading?.let { h ->
        Fact("Compass", "Headings are to true north" + (h.errorDegrees?.let { e -> ", within about ${e.toInt()}°" } ?: "") +
            ". Magnetic north is ${Units.fixed(kotlin.math.abs(h.declination), 1)}° ${if (h.declination >= 0) "east" else "west"} of true here.")
        if (!h.reliable) Note("The compass is unreliable: move away from metal and wave the phone in a figure eight.")
    }
    if (snap != null) {
        Section("Satellites")
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SkyPlot(snap, stale, size = 200.dp) }
        Text("Filled: in use · larger: stronger signal" + if (stale) " · faded: not heard from lately" else "",
            style = Type.small, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            snap.satellites.groupBy { it.constellation }.toSortedMap().forEach { (name, sats) ->
                Flag("${constellationName(name)} ${sats.count { it.usedInFix }}/${sats.size}")
            }
        }
    }
    Section("This phone")
    Fact("GPS chip", listOfNotNull(hardware.first, hardware.second?.toString()).joinToString(" · ").ifEmpty { "Not reported" })
    Fact("Permission", when (loc.access) {
        LocationAccess.PRECISE -> "Precise, while you use Bushline"
        LocationAccess.APPROXIMATE -> "Approximate only"
        LocationAccess.NONE -> if (live.locationBlocked) "Denied" else "Not granted"
    })
}

@Composable
private fun Readout(label: String, value: String, modifier: Modifier, alert: Boolean = false) {
    Column(modifier.heightIn(min = 56.dp).padding(vertical = 4.dp)) {
        Text(value, style = Type.big.copy(fontSize = 24.sp, color = if (alert) Alidade.MarkerInk else Alidade.Ink), maxLines = 1)
        Text(label, style = Type.small)
    }
}



private fun constellationName(c: String) = when (c) {
    "GALILEO" -> "Galileo"; "BEIDOU" -> "BeiDou"; "IRNSS" -> "NavIC"; "UNKNOWN" -> "Other"; else -> c
}

private fun gnssHardware(context: Context): Pair<String?, Int?> {
    val lm = context.getSystemService(LocationManager::class.java) ?: return null to null
    return lm.gnssHardwareModelName to lm.gnssYearOfHardware.takeIf { it > 0 }
}
