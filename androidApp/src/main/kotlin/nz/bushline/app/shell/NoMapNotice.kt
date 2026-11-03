package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapInsets
import nz.bushline.app.panels.ActionButton
import nz.bushline.app.panels.ActionRow
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type

/**
 * Shown over the empty map when no verified release exists on this phone: says so plainly
 * rather than leaving a blank sheet of paper that looks like a broken map.
 */
@Composable
fun NoMapNotice(hasServer: Boolean, net: nz.bushline.app.tileapi.NetStatus, insets: MapInsets, actions: ShellActions) {
    val d = LocalDensity.current
    val t = StatusText.noMap(hasServer, net)
    Box(
        Modifier.fillMaxSize().padding(top = with(d) { insets.top.toDp() }, bottom = with(d) { insets.bottom.toDp() }).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 340.dp).floating(RoundedCornerShape(16.dp)).background(Alidade.Sheet, RoundedCornerShape(16.dp))
                .padding(horizontal = 20.dp, vertical = 18.dp).semantics { paneTitle = "No map" }.testTag("no-map"),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.busy) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(18.dp), color = Alidade.Ink, strokeWidth = 2.dp)
                Text(t.title, style = Type.title, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            }
            Text(t.body, style = Type.body.copy(color = Alidade.Ink2), modifier = Modifier.padding(top = 6.dp))
            t.action?.let { a -> ActionRow { ActionButton(a.label, null, primary = true, onClick = statusAction(a, actions)) } }
        }
    }
}
