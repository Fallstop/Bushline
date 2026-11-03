package nz.bushline.app.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.MapCredits
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.isCampsite
import nz.bushline.app.shell.near
import nz.bushline.app.shell.point
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon

const val DEMO_FLAG = "Demo data, not DOC's national set"

/** Characteristics a page already shows in its header or flags. */
private val SHOWN = setOf("WEB_HUT_BUNKS", "WEB_FACILITIES_HUT", "WEB_FACILITIES_CAMP", "WEB_CATEGORY_CAMP", "USER_STATUS", "SYSTEM_STATUS")

private val SITE_COUNTS = setOf("WEB_NUM_SITES_NON_POWER", "WEB_NUM_SITES_POWER")

/** DOC's characteristic names in words; others are shown as DOC spells them. */
private val LABELS = mapOf(
    "WEB_NUM_SITES_NON_POWER" to "Unpowered sites", "WEB_NUM_SITES_POWER" to "Powered sites", "WEB_ACCESS_CAMP" to "Access",
    "WEB_DOGS_ALLOWED" to "Dogs", "WEB_LANDSCAPE" to "Landscape", "WEB_ACCEPTED_PASSES" to "Passes", "WEB_ACTIVITIES" to "Activities",
)

/** A hut or a campsite: the same named DOC point, with whatever DOC records about it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.HutPage(id: String, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val p = doc?.point(id) ?: return Header("Not in this map's DOC data", null, nav)
    val campsite = doc.isCampsite(p)
    val size = if (campsite) siteLabel(p) else bunkLabel(p.bunks)
    PeekArea {
        Header(p.name, listOfNotNull(size, fromYou(live, p.position)).joinToString(" · ").ifEmpty { null }, nav,
            kicker = if (campsite) listOfNotNull("DOC campsite", p.first("WEB_CATEGORY_CAMP")).joinToString(" · ") else p.kind ?: "DOC hut")
        PointActions(p.name, p.position, actions) { newPlace(p.name, p.position) }
    }
    val facilities = (p.characteristics["WEB_FACILITIES_HUT"].orEmpty() + p.characteristics["WEB_FACILITIES_CAMP"].orEmpty()).filterNotNull()
    val flags = listOfNotNull(if (doc.demo) DEMO_FLAG else null, p.userStatus?.lowercase()?.replaceFirstChar(Char::uppercase)) + facilities
    if (flags.isNotEmpty()) {
        FlowRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            flags.forEach { Flag(it, warn = it == DEMO_FLAG) }
        }
    }
    val record = recordFacts(p)
    if (record.isNotEmpty()) {
        Section("DOC record")
        record.forEach { (k, v) -> Fact(k, v) }
    }
    Section("Location")
    Fact("NZTM", grid(p.position))
    Fact("Lat, lon", Units.latLon(p.position.lat, p.position.lon))
    Fact("DOC asset", p.assetId)
    DocSource(doc)
    Note("Check DOC for bookings, fees and alerts before you go.")
}

/** DOC's public web characteristics, named as DOC names them, minus what the page shows already. */
fun recordFacts(p: DocHut): List<Pair<String, String>> = p.characteristics.entries
    .filter { (k, v) -> k.startsWith("WEB_") && k !in SHOWN && v.any { it != null } }
    // The header carries real site counts; DOC records unknown counts as 0, which is not worth a row.
    .filterNot { (k, _) -> k in SITE_COUNTS }
    .map { (k, v) -> (LABELS[k] ?: k.removePrefix("WEB_").lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)) to v.filterNotNull().joinToString(", ") }

private fun DocHut.first(name: String) = characteristics[name]?.firstOrNull { it != null }

/** "15 sites, 2 powered" from DOC's site counts. */
fun siteLabel(p: DocHut): String? {
    val plain = p.first("WEB_NUM_SITES_NON_POWER")?.toIntOrNull()
    val powered = p.first("WEB_NUM_SITES_POWER")?.toIntOrNull()
    val total = (plain ?: 0) + (powered ?: 0)
    if (plain == null && powered == null || total == 0) return null
    return "$total ${if (total == 1) "site" else "sites"}" + if ((powered ?: 0) > 0) ", $powered powered" else ""
}

/** How old the DOC data is; demo data says so. The full attribution is on Sources & licences. */
@Composable
fun DocSource(doc: DocSnapshot) = Note(
    if (doc.demo) "Demonstration DOC data, not DOC's verified national dataset."
    else "DOC open data" + (doc.snapshotDate?.let { d -> runCatching { " as of " + java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)
        .format(java.time.LocalDate.parse(d)) }.getOrNull() } ?: "") + ".",
)

@Composable
fun ColumnScope.NearbyList(at: LatLon, doc: DocSnapshot?, actions: ShellActions) {
    val near = doc?.near(at, 5_000.0, 3).orEmpty()
    if (near.isEmpty()) return
    Section(if (doc?.demo == true) "Nearby · demo DOC data" else "Nearby")
    near.forEachIndexed { i, n ->
        ListRow(n.name, null, "${Units.distance(n.distance)} ${Geo.compassWord(n.bearing)}",
            onClick = { actions.update { if (n.kind == DocKind.Track) it.selectTrack(n.id) else it.selectHut(n.id) } },
            leading = { KindMark(n.kind) }, divider = i != near.lastIndex)
    }
}
