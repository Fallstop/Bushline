package nz.bushline.shared.plan

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import nz.bushline.shared.geo.LatLon

/**
 * A stretch of a leg over one kind of line, as the walking network found it. A leg's runs cover it end
 * to end: each starts at [start] in the leg's points and ends where the next begins, sharing that point.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LegRun(
    val start: Int,
    /** The network's own number for the kind of line; [RunKind.of] reads it, so a kind added later still loads. */
    val kind: Int,
    val metres: Double,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val name: String? = null,
    /** Where a DOC track runs here, DOC's category: 1 formed walk, 2 tramping track, 3 route. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val doc: Int = 0,
)

/** The kinds of line in the walking network, numbered as its file numbers them. */
enum class RunKind(val code: Int) {
    FOOT_TRACK(0),
    /** Marked but not formed: poles or cairns over natural ground. */
    ROUTE(1),
    CYCLE_TRACK(2),
    /** Farm, forestry and four-wheel-drive tracks; nothing says the public may use one. */
    VEHICLE_TRACK(3),
    ROAD_UNMETALLED(4),
    ROAD_METALLED(5),
    ROAD_SEALED(6),
    HIGHWAY(7),
    MOTORWAY(8),
    FERRY(9),
    /** Not on any line: the straight stretch between a point and the network. */
    OFF(10);

    val isRoad: Boolean get() = this == ROAD_UNMETALLED || this == ROAD_METALLED || this == ROAD_SEALED || this == HIGHWAY

    companion object {
        fun of(code: Int): RunKind? = entries.firstOrNull { it.code == code }
    }
}

/** One piece of a way through the network, before it is part of a leg. */
data class NetworkPiece(val kind: Int, val flags: Int, val name: String?, val metres: Double, val points: List<LatLon>)

object NetworkLeg {
    private const val DOC_FLAG = 1 shl 1
    private const val DOC_CATEGORY_SHIFT = 5

    /**
     * The leg for a way the network found between [from] and [to]. When nothing along the network beat
     * the straight line ([followed] false) the leg is straight, exactly as with following switched off.
     */
    fun of(from: LatLon, to: LatLon, followed: Boolean, pieces: List<NetworkPiece>): Leg {
        val usable = pieces.filter { it.points.size >= 2 }
        if (!followed || usable.isEmpty()) return Leg(LegMode.STRAIGHT, listOf(Pt.of(from), Pt.of(to)))
        val points = mutableListOf<Pt>()
        val runs = usable.map { p ->
            val start = (points.size - 1).coerceAtLeast(0)
            points += (if (points.isEmpty()) p.points else p.points.drop(1)).map(Pt::of)
            LegRun(start, p.kind, p.metres, p.name?.ifBlank { null }, if (p.flags and DOC_FLAG != 0) (p.flags shr DOC_CATEGORY_SHIFT) and 3 else 0)
        }
        return Leg(LegMode.FOLLOWS_LINE, points, runs = runs)
    }
}

/** The points of each of a leg's runs, in order; one run of no known kind for a leg that has none. */
fun Leg.runLines(): List<Pair<LegRun?, List<Pt>>> =
    if (runs.isEmpty()) listOf(null to points)
    else runs.mapIndexed { i, r -> r to points.subList(r.start.coerceIn(0, points.lastIndex), ((runs.getOrNull(i + 1)?.start ?: points.lastIndex) + 1).coerceIn(1, points.size)) }

/** Metres of a leg that lie on the network rather than between a point and it. */
val Leg.onNetwork: Double get() = runs.filter { it.kind != RunKind.OFF.code }.sumOf { it.metres }
