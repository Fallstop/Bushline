package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.DocKind
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.shell.isCampsite
import nz.bushline.app.shell.near
import nz.bushline.app.shell.point
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.format.Units
import nz.bushline.shared.geo.LatLon


/** Characteristics a page already shows in its header or flags. */
private val SHOWN = setOf("WEB_HUT_BUNKS", "WEB_FACILITIES_HUT", "WEB_FACILITIES_CAMP", "WEB_CATEGORY_CAMP", "USER_STATUS", "SYSTEM_STATUS")

private val SITE_COUNTS = setOf("WEB_NUM_SITES_NON_POWER", "WEB_NUM_SITES_POWER")

/** DOC's characteristic names in words; others are shown as DOC spells them. */
private val LABELS = mapOf(
    "WEB_NUM_SITES_NON_POWER" to "Unpowered sites", "WEB_NUM_SITES_POWER" to "Powered sites", "WEB_ACCESS_CAMP" to "Access",
    "WEB_DOGS_ALLOWED" to "Dogs", "WEB_LANDSCAPE" to "Landscape", "WEB_ACCEPTED_PASSES" to "Passes", "WEB_ACTIVITIES" to "Activities",
)

/**
 * A hut or a campsite: what decides a trip first (bunks or sites, open or not, booking, height), any DOC
 * alert, then photos, facilities and DOC's own record. Where the data came from and when is under Coordinates.
 */
@Composable
fun ColumnScope.HutPage(id: String, doc: DocSnapshot?, actions: ShellActions, live: LiveUi, nav: PageNav) {
    val p = doc?.point(id) ?: return Header("Not in this map's DOC data", null, nav)
    val campsite = doc.isCampsite(p)
    val status = statusWord(p.userStatus)
    val guide = live.guide
    val read by rememberGuideEntry(guide, p.id)
    val e = read.entry
    val height = rememberPointHeight(p.position, SourceKind.DOC_OUT_SR_4326)
    PeekArea {
        Header(p.name, null, nav)
        val indent = Modifier.padding(start = headerIndent(nav))
        PlaceLine(p, campsite, warning = status?.takeIf { it != "Open" }, category = e?.category, booking = e?.let(::bookingWord),
            away = fromYou(live, p.position), modifier = indent)
        Readings(placeReadings(p, campsite, live.guide?.ref(p.id)?.bunks, height))
        // Alerts come before anything to do here: they can close the way in.
        if (guide != null && read != GuideRead.Loading) GuideAlertsFor(guide, p.id, e?.url)
        PointActions(p.name, p.position, actions) { newPlace(p.name, p.position) }
    }
    val facilities = (p.characteristics["WEB_FACILITIES_HUT"].orEmpty() + p.characteristics["WEB_FACILITIES_CAMP"].orEmpty()).filterNotNull()
    when {
        guide != null && e != null -> GuideBody(e, guide, guideFacts(e), e.facilities.ifEmpty { facilities }, alerts = false)
        // Read in a moment from the phone's storage; DOC's older record would only flash up first.
        guide != null && read == GuideRead.Loading -> Unit
        // No guide record, or one that could not be read: DOC's own record, as before the guide.
        else -> {
            Facilities(facilities)
            val record = recordFacts(p)
            if (record.isNotEmpty()) {
                Section("Details")
                record.forEach { (k, v) -> Fact(k, v) }
            }
            Note("Check DOC for bookings, fees and alerts before you go.")
        }
    }
    NearbyList(p.position, doc, actions, skip = p.id)
    Coordinates(p.position) {
        Fact("DOC asset", p.assetId)
        docDate(doc)?.let { Fact("DOC data", it) }
        if (e != null && guide != null) guideDate(guide)?.let { Fact("DOC guide", it) }
    }
}

/**
 * One line of words under the name: "Closed" (or any status but open) in red when DOC lists it so, what kind of place it is, whether
 * it must be booked, and how far it is from you.
 */
@Composable
private fun PlaceLine(p: DocHut, campsite: Boolean, warning: String?, category: String?, booking: String?, away: String?, modifier: Modifier) {
    val kind = PlaceWords.kind(category ?: if (campsite) p.first("WEB_CATEGORY_CAMP") else p.kind, campsite)
    val powered = if (campsite) p.first("WEB_NUM_SITES_POWER")?.toIntOrNull()?.takeIf { it > 0 }?.let { "$it powered" } else null
    val words = listOfNotNull(kind, powered, PlaceWords.booking(booking), away).joinToString(" · ")
    Text(buildAnnotatedString {
        warning?.let { withStyle(SpanStyle(color = Alidade.MarkerInk, fontWeight = FontWeight.SemiBold)) { append("$it · ") } }
        append(words)
    }, style = Type.body.copy(color = Alidade.Ink2), modifier = modifier.padding(top = 2.dp))
}

/**
 * Numbers only: bunks or sites, and height. The guide's bunk count is newer than the national snapshot's
 * (Awaroa: 26, not 30). Anything unknown is left out, never guessed.
 */
private fun placeReadings(p: DocHut, campsite: Boolean, guideBunks: Int?, height: Double?): List<Reading> = listOfNotNull(
    if (campsite) siteTotal(p)?.let { reading("$it", if (it == 1) "site" else "sites") }
    else (guideBunks ?: bunkCount(p.bunks))?.let { reading("$it", if (it == 1) "bunk" else "bunks") },
    height?.let { reading("${Units.number(altitude(it))} m", "altitude", "Altitude about ${Units.number(altitude(it))} metres") },
)

/** DOC's status codes in words: "CLSD" is "Closed". */
fun statusWord(raw: String?): String? = when (raw?.trim()?.uppercase()) {
    null, "" -> null
    "OPEN" -> "Open"
    "CLSD", "CLOSED" -> "Closed"
    else -> raw.trim().lowercase().replaceFirstChar(Char::uppercase)
}

/** To 10 m from 100 m up, as a map's spot heights are read; below that, to the metre, so a beach is not "0 m". */
fun altitude(metres: Double): Double = if (metres >= 100) Math.round(metres / 10.0) * 10.0 else Math.round(metres).toDouble()

private fun bunkCount(raw: String?): Int? = raw?.let { Regex("^\\d+").find(it.trim())?.value?.toIntOrNull() }

/** Grid reference and lat/lon, closed until wanted; Copy and Share above send the same point. */
@Composable
fun Coordinates(at: LatLon, more: @Composable () -> Unit = {}) = Disclosure("Coordinates", Modifier.testTag("coordinates")) {
    Fact("NZTM grid", grid(at))
    Fact("Lat, lon", Units.latLon(at.lat, at.lon))
    more()
}

/** DOC's public web characteristics, named as DOC names them, minus what the page shows already. */
fun recordFacts(p: DocHut): List<Pair<String, String>> = p.characteristics.entries
    .filter { (k, v) -> k.startsWith("WEB_") && k !in SHOWN && v.any { it != null } }
    // The header carries real site counts; DOC records unknown counts as 0, which is not worth a row.
    .filterNot { (k, _) -> k in SITE_COUNTS }
    .map { (k, v) -> (LABELS[k] ?: k.removePrefix("WEB_").lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)) to v.filterNotNull().joinToString(", ") }

private fun DocHut.first(name: String) = characteristics[name]?.firstOrNull { it != null }

/** All of a campsite's sites, powered or not; null when DOC records none. */
fun siteTotal(p: DocHut): Int? {
    val plain = p.first("WEB_NUM_SITES_NON_POWER")?.toIntOrNull()
    val powered = p.first("WEB_NUM_SITES_POWER")?.toIntOrNull()
    return ((plain ?: 0) + (powered ?: 0)).takeIf { it > 0 }
}

/** How old the DOC data is. The full attribution is on About Bushline. */
@Composable
fun DocSource(doc: DocSnapshot) = Note("DOC open data" + (docDate(doc)?.let { " as of $it" } ?: "") + ".")

/** "3 Nov 2026" from DOC's snapshot date. */
fun docDate(doc: DocSnapshot): String? = doc.snapshotDate?.let { d ->
    runCatching { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(java.time.LocalDate.parse(d)) }.getOrNull()
}

@Composable
fun ColumnScope.NearbyList(at: LatLon, doc: DocSnapshot?, actions: ShellActions, skip: String? = null,
                           points: Boolean = false, title: String = "Nearby") {
    val near = remember(at, doc, skip, points) {
        doc?.near(at, 5_000.0, if (points) 12 else 4).orEmpty().filter { it.id != skip && (!points || it.kind != DocKind.Track) }.take(3)
    }
    if (near.isEmpty()) return
    Section(title)
    near.forEachIndexed { i, n ->
        ListRow(n.name, null, "${Units.distance(n.distance)} ${Geo.compassWord(n.bearing)}",
            onClick = { actions.update { if (n.kind == DocKind.Track) it.selectTrack(n.id) else it.selectHut(n.id) } },
            leading = { KindMark(n.kind) }, divider = i != near.lastIndex)
    }
}

/** Huts and campsites at the ends of a DOC track's pieces: where a walk on it starts, stops or stays. */
@Composable
fun ColumnScope.TrackStops(t: nz.bushline.shared.doc.DocTrack, doc: DocSnapshot?, actions: ShellActions) {
    val stops = remember(t, doc) {
        t.parts.filter { it.size >= 2 }.flatMap { listOf(it.first(), it.last()) }
            .flatMap { end -> doc?.near(end, STOP_METRES, 6).orEmpty().filter { it.kind != DocKind.Track } }
            .distinctBy { it.id }.take(4)
    }
    if (stops.isEmpty()) return
    Section("Huts and campsites")
    stops.forEachIndexed { i, n ->
        ListRow(n.name, n.kind.label, null, onClick = { actions.update { it.selectHut(n.id) } },
            leading = { KindMark(n.kind) }, divider = i != stops.lastIndex)
    }
}

private const val STOP_METRES = 400.0
