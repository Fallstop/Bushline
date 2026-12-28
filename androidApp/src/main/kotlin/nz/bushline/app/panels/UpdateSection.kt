package nz.bushline.app.panels

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.update.AppUpdates
import nz.bushline.app.update.UpdatePhase
import nz.bushline.app.update.UpdateProblem
import nz.bushline.app.update.UpdateUi
import nz.bushline.shared.format.Units
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Updating the app itself: how it stands, the one thing to do about it, and whether it happens unasked. */
@Composable
fun UpdateSection(updates: AppUpdates, walking: Boolean) {
    val ui by updates.state.collectAsStateWithLifecycle()
    UpdateSection(ui, walking, updates)
}

@Composable
internal fun UpdateSection(ui: UpdateUi, walking: Boolean, updates: AppUpdates) {
    val context = LocalContext.current
    val release = ui.release
    Section("Updates")
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Text(UpdateText.title(ui), style = Type.label)
        UpdateText.detail(ui, walking, System.currentTimeMillis())?.let {
            Text(it, style = if (ui.problem == null) Type.small else Type.small.copy(color = Alidade.MarkerInk))
        }
    }
    ActionRow {
        when (ui.phase) {
            is UpdatePhase.Downloading -> ActionButton("Stop", null, updates::stop)
            UpdatePhase.Ready, UpdatePhase.Installing -> ActionButton("Install", Icons.Check, updates::install, Modifier.testTag("update-install"),
                primary = true, enabled = !walking && ui.phase == UpdatePhase.Ready)
            UpdatePhase.Checking -> ActionButton("Check now", null, {}, enabled = false)
            UpdatePhase.Idle -> if (release == null) ActionButton("Check now", null, updates::check)
                else ActionButton("Download (${Units.bytes(release.bytes)})", Icons.Download, updates::download, primary = true)
        }
        if (release != null) ActionButton("Release notes", null, {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }
        })
    }
    Toggle("Automatic updates", ui.automatic, last = true, onChange = updates::setAutomatic)
}

internal object UpdateText {
    fun title(ui: UpdateUi): String {
        val release = ui.release
        val phase = ui.phase
        return when {
            phase == UpdatePhase.Checking -> "Checking"
            phase is UpdatePhase.Downloading && release != null -> "Downloading ${Units.bytes(phase.done)} of ${Units.bytes(release.bytes)}"
            release == null -> if (ui.checkedAt == null) "Not checked yet" else "Up to date"
            phase == UpdatePhase.Idle -> "Version ${release.name} available"
            else -> "Version ${release.name} ready"
        }
    }

    fun detail(ui: UpdateUi, walking: Boolean, now: Long): String? = when {
        ui.problem != null -> when (ui.problem) {
            UpdateProblem.Check -> "Could not check for updates."
            UpdateProblem.Download -> "Could not download the update."
            UpdateProblem.Space -> "Not enough free space."
            UpdateProblem.File -> "The file was damaged and has been deleted."
            UpdateProblem.Signature -> "Signed with a different key, so it cannot install over this app."
            UpdateProblem.Install -> "Could not install the update."
        }
        ui.phase == UpdatePhase.Ready || ui.phase == UpdatePhase.Installing ->
            if (walking) "End the current walk before installing." else "Bushline closes while installing."
        ui.phase == UpdatePhase.Idle && ui.release != null -> if (ui.automatic) "Will download on an unmetered network" else null
        ui.phase == UpdatePhase.Idle -> ui.checkedAt?.let { "Checked ${ago(it, now)}" }
        else -> null
    }

    /** Only something to act on: a download that is under way or waits for Wi-Fi is not. */
    fun alert(ui: UpdateUi?): String? = when {
        ui?.release == null -> null
        ui.phase == UpdatePhase.Ready -> "Update ready to install"
        ui.phase == UpdatePhase.Idle -> "Update available"
        else -> null
    }

    private fun ago(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val day = { t: Long -> Instant.ofEpochMilli(t).atZone(zone).toLocalDate() }
        return when (val days = ChronoUnit.DAYS.between(day(at), day(now))) {
            1L -> "yesterday"
            in 2..Int.MAX_VALUE -> "$days days ago"
            else -> "today"
        }
    }
}
