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
        if (offlineMetres > 0) "${Units.distance(offlineMetres)} has no elevation on this phone. Connect, or download this area with Elevation, to fill it in." else null,
        if (!p.complete && p.hasHeights) "Climb and descent count the covered ${Units.distance(p.coveredMetres)} only." else null,
    )

    fun noHeights(): String =
        if (offlineMetres > 0) "Elevation for this line isn't on this phone. Connect, or download this area with Elevation."
        else "No elevation data along this line in this map release."

    fun sampling(): String {
        val lat = p.positionAt(0.0)?.lat ?: -41.0
        val z = p.coarsestZoom ?: index.layer.maxZoom
        val pixel = 2 * PI * 6_378_137.0 * cos(lat * PI / 180) / (index.layer.tileSize.toDouble() * (1 shl z))
        return "Every ${metres(p.spacingMetres)} along the line · elevation grid about ${metres(pixel)}"
    }

    /** Sources the release does not mark NZVD2016, with what their metadata says instead. */
    fun unverifiedSources(): String? {
        if (!datumWarn) return null
        val list = (index.layer.original["bushline"] as? JsonObject)?.get("sources") as? JsonArray ?: return null
        val used = index.cells.flatMap { it.sourceIds }.toSet()
        return list.mapNotNull { it as? JsonObject }.filter { s ->
            (s["id"] as? JsonPrimitive)?.contentOrNull in used && (s["verticalDatum"] as? JsonPrimitive)?.contentOrNull != "NZVD2016"
        }.mapNotNull { (it["title"] as? JsonPrimitive)?.contentOrNull }.distinct().joinToString("; ")
            .ifEmpty { null }?.let { "$it: no vertical datum stated" }
    }

    fun description(): String = "Terrain profile, ${Units.distance(p.length)}, " +
        "${Units.number(p.minMetres ?: 0.0)} to ${Units.number(p.maxMetres ?: 0.0)} metres, climb ${Units.number(p.ascentMetres)} metres, " +
        "descent ${Units.number(p.descentMetres)} metres. ${datumFlag()}." + notes().joinToString(" ", prefix = " ")

    private fun metres(m: Double) = if (m < 10) "${"%.1f".format(java.util.Locale.ROOT, m)} m" else "${m.roundToInt()} m"
}
