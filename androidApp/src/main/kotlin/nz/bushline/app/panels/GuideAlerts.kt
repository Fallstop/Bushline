package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.AlertAge
import nz.bushline.app.doc.AlertFreshness
import nz.bushline.app.doc.AlertsAsOf
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.shell.Detent
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuideAlert

/**
 * A place's DOC alerts, or, when it has none and the alert data has gone stale, one quiet line saying so.
 * [url] is the place's DOC page.
 */
@Composable
fun GuideAlertsFor(guide: DocGuide, id: String, url: String?, compact: ShellActions? = null) {
    val asOf = AlertAge.of(guide)
    val alerts = guide.alerts(id)?.alerts.orEmpty()
    if (alerts.isNotEmpty()) return AlertNote(alerts, asOf, url, compact)
    if (asOf?.freshness == AlertFreshness.Stale) DocNote("No DOC alerts as of ${asOf.date} · doc.govt.nz", url, Modifier.padding(top = 12.dp))
}

/**
 * DOC's current alerts, closed to their headings, each with how long DOC has had it up: the one thing on
 * a guide page tinted as a warning. Opened, each shows DOC's words and when this copy was checked. Closed,
 * the check date shows only when it matters: a few days old beside a recent alert, or two weeks old.
 */
@Composable
fun AlertNote(alerts: List<GuideAlert>, asOf: AlertsAsOf?, url: String?, compact: ShellActions? = null) {
    if (alerts.isEmpty()) return
    var open by rememberSaveable(alerts.first().heading) { mutableStateOf(false) }
    // A long collection of alerts must still be visible with the map at its largest.
    if (compact != null && !open) {
        val label = if (alerts.size == 1) "DOC alert" else "${alerts.size} DOC alerts"
        Row(
            Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Alidade.Warn)
                .clickable(role = Role.Button, onClickLabel = "Read alerts") {
                    open = true
                    compact.update { it.copy(detent = Detent.Full) }
                }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Alert, null, tint = Alidade.MarkerInk, modifier = Modifier.size(17.dp))
            val old = asOf?.takeIf { it.freshness != AlertFreshness.Current }?.let { " · ${it.date}" }.orEmpty()
            Text("$label$old · ${alerts.first().heading}", style = Type.label.copy(color = Alidade.MarkerInk),
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
            Icon(Icons.Chevron, null, tint = Alidade.MarkerInk, modifier = Modifier.size(16.dp).rotate(180f))
        }
        return
    }
    val since = alerts.map(AlertAge::since)
    val faded = Alidade.MarkerInk.copy(alpha = 0.75f)
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Alidade.Warn)
            .clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Alert, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(17.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                alerts.forEachIndexed { i, a ->
                    val heading = buildAnnotatedString {
                        append(a.heading)
                        since[i]?.let { withStyle(SpanStyle(color = faded, fontWeight = FontWeight.Normal)) { append(" · " + AlertAge.formatSince(it)) } }
                    }
                    Text(heading, style = Type.body.copy(color = Alidade.MarkerInk, fontWeight = FontWeight.Medium),
                        modifier = Modifier.padding(top = if (i == 0) 0.dp else if (open) 14.dp else 4.dp))
                    if (open) Blocks(a.blocks, ink = Alidade.Ink2)
                    if (open) a.links.forEach { DocNote(it.text, it.url, Modifier.padding(top = 6.dp)) }
                    // DOC usually ends an alert with when it was last reviewed; the date is added only when it does not.
                    val date = a.date
                    if (open && date != null && a.blocks.none { date in it.text }) Text(date, style = Type.small, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Icon(Icons.Chevron, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(16.dp).rotate(if (open) 0f else 180f))
        }
        val old = asOf != null && asOf.freshness != AlertFreshness.Current
        val line = when {
            asOf == null -> if (open) "Latest on doc.govt.nz" else null
            open -> "DOC alerts as of ${asOf.date}" + if (old) " · latest on doc.govt.nz" else ""
            AlertAge.showChecked(asOf, since) -> "Checked with DOC on ${asOf.date}"
            else -> null
        }
        line?.let { DocNote(it, url.takeIf { open && old }, Modifier.padding(start = 27.dp, top = 10.dp)) }
    }
}

/** A small line that opens DOC's page when there is one to open. */
@Composable
private fun DocNote(text: String, url: String?, modifier: Modifier) {
    val uri = LocalUriHandler.current
    Text(text, style = if (url == null) Type.small else Type.small.copy(color = Alidade.Ink2, textDecoration = TextDecoration.Underline),
        modifier = modifier.then(if (url == null) Modifier else Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(url) } }))
}
