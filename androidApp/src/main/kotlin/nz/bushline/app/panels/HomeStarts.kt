package nz.bushline.app.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type

/** All four actions stay named on small displays. The ruler itself is still a measurement shortcut. */
@Composable
fun HomeStarts(plan: () -> Unit, record: () -> Unit, measure: () -> Unit, library: () -> Unit, download: Float? = null) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (maxWidth.value / LocalDensity.current.fontScale < 282) {
            Column {
                Row {
                    Start("Plan a route", Icons.Route, "plan", plan, Modifier.weight(1f))
                    Start("Record a walk", null, "record", record, Modifier.weight(1f))
                }
                Row {
                    Start("Measure", Icons.Measure, "measure", measure, Modifier.weight(1f))
                    Start("Library", Icons.Library, "library", library, Modifier.weight(1f), download)
                }
            }
        } else Row {
            Start("Plan a route", Icons.Route, "plan", plan, Modifier.weight(1.09f))
            Start("Record a walk", null, "record", record, Modifier.weight(1.2f))
            Start("Measure", Icons.Measure, "measure", measure, Modifier.weight(.9f))
            Start("Library", Icons.Library, "library", library, Modifier.weight(.81f), download)
        }
    }
}

@Composable
private fun Start(label: String, icon: ImageVector?, tag: String, click: () -> Unit, modifier: Modifier, progress: Float? = null) {
    val status = if (progress == null) Modifier else Modifier
        .semantics { stateDescription = "Downloading an area, ${(progress * 100).toInt()}%" }
        .drawBehind {
            val y = size.height - 2.dp.toPx()
            val x = size.width * .2f
            drawLine(Alidade.Line2, Offset(x, y), Offset(size.width - x, y), 2.dp.toPx())
            drawLine(Alidade.Fix, Offset(x, y), Offset(x + (size.width - x * 2) * progress.coerceIn(0f, 1f), y), 2.dp.toPx())
        }
    Column(
        modifier.heightIn(min = 48.dp).clip(ButtonShape).clickable(role = Role.Button, onClick = click)
            .testTag(tag).then(status).padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) Icon(icon, null, tint = Alidade.Ink, modifier = Modifier.size(22.dp))
        else Canvas(Modifier.size(22.dp)) {
            drawCircle(Alidade.Marker, radius = 5.dp.toPx())
            drawCircle(Alidade.Marker, radius = 9.dp.toPx(), style = Stroke(1.7.dp.toPx()))
        }
        Text(label, style = Type.section.copy(fontSize = 14.sp, lineHeight = 17.sp), textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 3.dp))
    }
}
