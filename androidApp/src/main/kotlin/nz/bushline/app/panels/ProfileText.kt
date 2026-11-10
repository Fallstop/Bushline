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

    /** What the heights are measured from, in words first and the datum's name after. */
    fun datum(): String = when (p.datum) {
        DatumSummary.NZVD2016 -> "Above sea level (NZVD2016)"
        DatumSummary.UNVERIFIED, null -> "Probably above sea level; the survey doesn't say"
        DatumSummary.MIXED -> "Above sea level (NZVD2016) for ${Units.distance(p.verifiedMetres)}; " +
            "the survey doesn't say for ${Units.distance(p.coveredMetres - p.verifiedMetres)}"
    }

    fun notes(): List<String> = listOfNotNull(
        if (noDataMetres > 0) "No heights for ${Units.distance(noDataMetres)} (sea, or beyond the map), left as a gap." else null,
        if (offlineMetres > 0) "No heights for ${Units.distance(offlineMetres)}: they aren't on this phone and there's no signal. Download this area, or try again with signal." else null,
        if (p.degraded) "Some heights are less detailed, because the finer ones couldn't be read." else null,
        if (!p.complete && p.hasHeights) "Climb and descent count only the ${Units.distance(p.coveredMetres)} with heights." else null,
    )

    fun noHeights(): String =
        if (offlineMetres > 0) "Heights for this line aren't on this phone and there's no signal. Download this area, or try again with signal."
        else "The map has no heights along this line."

    fun sampling(): String {
        val lat = p.pixelLatitude
        val z = p.coarsestZoom ?: index.layer.maxZoom
        val pixel = 2 * PI * 6_378_137.0 * cos(lat * PI / 180) / (index.layer.tileSize.toDouble() * (1 shl z))
        return "A height every ${metres(p.spacingMetres)} along the line, from a grid about ${metres(pixel)} across"
    }

    /** Sources of the cells whose pixels went into these heights. */
    private val used: Set<String> = index.cells.filter { ((it.x.toLong() shl 32) or it.y.toLong()) in p.cells }.flatMap { it.sourceIds }.toSet()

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
        "descent ${Units.number(p.descentMetres)} metres. Heights ${datum().replaceFirstChar { it.lowercase() }}." + notes().joinToString(" ", prefix = " ")

    private fun metres(m: Double) = if (m < 10) "${"%.1f".format(java.util.Locale.ROOT, m)} m" else "${m.roundToInt()} m"
}
