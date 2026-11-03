package nz.bushline.app.panels

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nz.bushline.shared.elevation.DatumSummary
import nz.bushline.shared.elevation.DemGap
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.format.Units
import nz.bushline.shared.tileapi.CellIndex
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.roundToInt

/** Every sentence a terrain profile says about itself: datum, gaps and how it was sampled. */
class ProfileText(private val p: DemProfile, private val index: CellIndex) {
    val offlineMetres = p.gaps.filter { it.why == DemGap.NOT_ON_PHONE }.sumOf { it.to - it.from }
    val noDataMetres = p.gaps.filter { it.why == DemGap.NO_DATA }.sumOf { it.to - it.from }
    val datumWarn = p.datum != DatumSummary.NZVD2016

    fun datumFlag(): String = when (p.datum) {
        DatumSummary.NZVD2016 -> "Heights NZVD2016"
        DatumSummary.UNVERIFIED, null -> "Height datum unverified"
        DatumSummary.MIXED -> "NZVD2016 for ${Units.distance(p.verifiedMetres)} · datum unverified for ${Units.distance(p.coveredMetres - p.verifiedMetres)}"
    }

    fun notes(): List<String> = listOfNotNull(
        if (noDataMetres > 0) "No elevation data for ${Units.distance(noDataMetres)} (sea, or beyond the map's coverage), left as a gap." else null,
        if (offlineMetres > 0) "${Units.distance(offlineMetres)} couldn't be read: not on this phone, and not reachable now. Connect, or download this area with Elevation, then try again." else null,
        if (p.degraded) "Some of this line used a coarser elevation grid because finer tiles couldn't be read." else null,
        if (!p.complete && p.hasHeights) "Climb and descent count the covered ${Units.distance(p.coveredMetres)} only." else null,
    )

    fun noHeights(): String =
        if (offlineMetres > 0) "Elevation for this line couldn't be read: not on this phone, and not reachable now. Connect, or download this area with Elevation."
        else "No elevation data along this line in this map release."

    fun sampling(): String {
        val lat = p.positionAt(0.0)?.lat ?: -41.0
        val z = p.coarsestZoom ?: index.layer.maxZoom
        val pixel = 2 * PI * 6_378_137.0 * cos(lat * PI / 180) / (index.layer.tileSize.toDouble() * (1 shl z))
        return "Every ${metres(p.spacingMetres)} along the line · elevation grid about ${metres(pixel)}"
    }

    /** Sources of the cells the line passes through; every height on it comes from one of these. */
    private val used: Set<String> by lazy {
        val z = index.layer.cellZoom
        val n = (1 shl z).toDouble()
        val cells = (0 until p.size).mapNotNull { i -> p.positionAt(p.distanceAt(i)) }.map { at ->
            floor((at.lon + 180) / 360 * n).toInt() to floor((1 - ln(tan(PI / 4 + at.lat * PI / 360)) / PI) / 2 * n).toInt()
        }.toSet()
        index.cells.filter { (it.x to it.y) in cells }.flatMap { it.sourceIds }.toSet()
    }

    /** The source records' own attribution for these heights, as the licensors ask for it. */
    fun credit(): String? {
        val sources = nz.bushline.app.map.ReleaseSources.of(index.layer).filter { it.id in used }.ifEmpty { return null }
        return sources.map { s -> s.attribution ?: "${s.licensors.joinToString(", ")}, ${nz.bushline.app.map.MapCredits.licence(s.licence)}" }
            .distinct().joinToString("\n")
    }

    /** Sources under the line the release does not mark NZVD2016, with what their metadata says instead. */
    fun unverifiedSources(): String? {
        if (!datumWarn) return null
        val list = (index.layer.original["bushline"] as? JsonObject)?.get("sources") as? JsonArray ?: return null
        return list.mapNotNull { it as? JsonObject }.filter { (it["id"] as? JsonPrimitive)?.contentOrNull in used }.mapNotNull { s ->
            val stated = (s["verticalDatum"] as? JsonPrimitive)?.contentOrNull
            if (stated == "NZVD2016") return@mapNotNull null
            val title = (s["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            if (stated == null || stated == "unverified") "$title: no vertical datum stated" else "$title: states $stated, not NZVD2016"
        }.distinct().joinToString("; ").ifEmpty { null }
    }

    fun description(): String = "Terrain profile, ${Units.distance(p.length)}, " +
        "${Units.number(p.minMetres ?: 0.0)} to ${Units.number(p.maxMetres ?: 0.0)} metres, climb ${Units.number(p.ascentMetres)} metres, " +
        "descent ${Units.number(p.descentMetres)} metres. ${datumFlag()}." + notes().joinToString(" ", prefix = " ")

    private fun metres(m: Double) = if (m < 10) "${"%.1f".format(java.util.Locale.ROOT, m)} m" else "${m.roundToInt()} m"
}
