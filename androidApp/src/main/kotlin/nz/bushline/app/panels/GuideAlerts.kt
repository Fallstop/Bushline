package nz.bushline.app.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.AlertAge
import nz.bushline.app.doc.AlertFreshness
import nz.bushline.app.doc.AlertsAsOf
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.doc.GuideAlert

/**
 * A place's DOC alerts, or, when it has none and the alert data has gone stale, one quiet line saying so.
 * [url] is the place's DOC page, where a stale alert sends the reader.
 */
@Composable
fun GuideAlertsFor(guide: DocGuide, id: String, url: String?) {
    val asOf = AlertAge.of(guide)
    val alerts = guide.alerts(id)?.alerts.orEmpty()
    if (alerts.isNotEmpty()) return AlertNote(alerts, asOf, url)
    if (asOf?.freshness == AlertFreshness.Stale) DocNote("Alerts not checked since ${asOf.date} — check doc.govt.nz", url, Modifier.padding(top = 12.dp))
}

/**
 * DOC's current alerts, closed to their headings: the one thing on a guide page tinted as a warning.
 * Opened, each shows DOC's words and how old this copy is. Past three days the age shows closed too;
 * past two weeks the words are left out and only the headings stay, with the way to DOC's page.
 */
@Composable
fun AlertNote(alerts: List<GuideAlert>, asOf: AlertsAsOf?, url: String?) {
    if (alerts.isEmpty()) return
    val stale = asOf?.freshness == AlertFreshness.Stale
    var open by rememberSaveable(alerts.first().heading) { mutableStateOf(false) }
    val opened = open && !stale
    Column(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Alidade.Warn)
            .then(if (stale) Modifier else Modifier.clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" })
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Alert, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(17.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                alerts.forEachIndexed { i, a ->
                    Text(a.heading, style = Type.body.copy(color = Alidade.MarkerInk, fontWeight = FontWeight.Medium),
                        modifier = Modifier.padding(top = if (i == 0) 0.dp else if (opened) 14.dp else 4.dp))
                    if (opened) Blocks(a.blocks, ink = Alidade.Ink2)
                    if (opened) a.links.forEach { DocNote(it.text, it.url, Modifier.padding(top = 6.dp)) }
                    // DOC usually ends an alert with when it was last reviewed; the date is added only when it does not.
                    val date = a.date
                    if (opened && date != null && a.blocks.none { date in it.text }) Text(date, style = Type.small, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (!stale) Icon(Icons.Chevron, null, tint = Alidade.MarkerInk, modifier = Modifier.padding(top = 1.dp).size(16.dp).rotate(if (open) 0f else 180f))
        }
        val line = when {
            asOf == null -> if (opened) "Check doc.govt.nz for the latest." else null
            stale -> "DOC alerts as of ${asOf.date} — check doc.govt.nz for the latest"
            // Said with the headings, opened or not: an old "Track closed" must not read as today's.
            asOf.freshness == AlertFreshness.Aging -> "DOC alerts as of ${asOf.date}; may be out of date — check doc.govt.nz"
            !opened -> null
            else -> "DOC alerts as of ${asOf.date}."
        }
        line?.let { DocNote(it, url.takeIf { stale || asOf?.freshness == AlertFreshness.Aging }, Modifier.padding(start = 27.dp, top = 10.dp)) }
    }
}

/** A small line that opens DOC's page when there is one to open. */
@Composable
private fun DocNote(text: String, url: String?, modifier: Modifier) {
    val uri = LocalUriHandler.current
    Text(text, style = if (url == null) Type.small else Type.small.copy(color = Alidade.Ink2, textDecoration = TextDecoration.Underline),
        modifier = modifier.then(if (url == null) Modifier else Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(url) } }))
}
