package nz.bushline.app.panels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.LocationWhy
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.app.tracking.LocationAccess

/**
 * Why Bushline wants location, asked only when the user did something that needs it. Android's own
 * dialog follows Continue; once Android has stopped asking, the page leads to Settings instead.
 */
@Composable
fun ColumnScope.LocationAskPage(why: LocationWhy, actions: ShellActions, live: LiveUi) {
    val approximate = live.location.access == LocationAccess.APPROXIMATE
    val blocked = live.locationBlocked
    val (title, purpose) = when (why) {
        LocationWhy.Position -> "Show where you are" to
            "Bushline puts you on the map as a blue dot inside a circle showing how accurate it is, so you can see where you are on a track or route."
        LocationWhy.Satellites -> "See your position" to
            "The Position page shows your grid reference, height and accuracy, and the satellites in view."
        LocationWhy.Record -> "Record your walk" to
            "Bushline records where you walk while you follow, with the screen off too. Pause or end it in Bushline, or from its notification if you allow notifications."
    }
    PeekArea {
        PageHeader(title, null, kicker = "Location")
        Text(purpose, style = Type.body, modifier = Modifier.padding(top = 6.dp))
        if (approximate) Text("Right now Bushline has approximate location only, which can be kilometres out. That isn't enough to show you on a track.",
            style = Type.body.copy(color = Alidade.Ink), modifier = Modifier.padding(top = 8.dp))
        val next = when {
            blocked -> "Android won't ask again. In Settings, open Permissions, then Location. Choose Allow only while using the app, and turn on Use precise location."
            approximate -> "Next, Android asks. Choose Change to precise location."
            else -> "Next, Android asks. Choose While using the app, and leave Precise on."
        }
        Text(next, style = Type.meta.copy(color = Alidade.Ink2), modifier = Modifier.padding(top = 10.dp).testTag("location-next"))
        ActionRow {
            ActionButton(when { blocked -> "Open settings"; approximate -> "Allow precise"; else -> "Continue" }, null, actions.live.allowLocation,
                primary = true, modifier = Modifier.testTag("location-allow"))
            ActionButton("Not now", null, actions.live.declineLocation)
        }
    }
    Section("Good to know")
    Reason(Icons.Satellite, "GPS works without signal", "It needs a view of the sky, not a phone network.")
    Reason(Icons.Locate, "Your position stays on this phone", "Bushline never sends it unless you share it. Map tiles for where you look still come from its server unless you downloaded them.")
    Reason(Icons.Pause, "Only while you use it", "Location stops when you leave Bushline, unless a walk is recording.")
}

@Composable
private fun Reason(icon: ImageVector, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Mark(icon, Alidade.Tint, Alidade.Ink)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = Type.label)
            Text(detail, style = Type.small.copy(color = Alidade.Ink2))
        }
    }
}
