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
    /** Closed by its source when the network was built (DOC's closures, mostly); routed over only for want of an open way. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val closed: Boolean = false,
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
    private const val CLOSED_FLAG = 1 shl 2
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
            LegRun(start, p.kind, p.metres, p.name?.ifBlank { null }, if (p.flags and DOC_FLAG != 0) (p.flags shr DOC_CATEGORY_SHIFT) and 3 else 0, p.flags and CLOSED_FLAG != 0)
        }
        return Leg(LegMode.FOLLOWS_LINE, points, runs = runs)
    }
}

/**
 * Whether the runs' starts are in order and inside the points, as [NetworkLeg.of] writes them. A leg
 * from a damaged file whose runs are not is drawn and measured as one line, like a leg without runs.
 */
private val Leg.runsFit: Boolean get() = runs.isNotEmpty() && runs.first().start == 0 && runs.last().start < points.lastIndex &&
    (1 until runs.size).all { runs[it - 1].start < runs[it].start }

/** The points of each of a leg's runs, in order; one run of no known kind for a leg that has none. */
fun Leg.runLines(): List<Pair<LegRun?, List<Pt>>> =
    if (!runsFit) listOf(null to points)
    else runs.mapIndexed { i, r -> r to points.subList(r.start.coerceIn(0, points.lastIndex), ((runs.getOrNull(i + 1)?.start ?: points.lastIndex) + 1).coerceIn(1, points.size)) }

/** Metres of a leg that lie on the network rather than between a point and it. */
val Leg.onNetwork: Double get() = runs.sumOf { if (it.kind < 0 || it.kind == RunKind.OFF.code) 0.0 else it.metres }

/**
 * What a stretch runs over, as a tramper sorts it: every road surface is one, a cycle track is a track,
 * and a foot track DOC calls a route is a route, since DOC manages it. [OTHER] is a kind this build
 * does not know.
 */
enum class Ground { TRACK, ROUTE, VEHICLE_TRACK, ROAD, HIGHWAY, FERRY, OTHER, OFF }

val LegRun.ground: Ground get() = when (RunKind.of(kind)) {
    RunKind.OFF -> Ground.OFF
    RunKind.ROUTE -> Ground.ROUTE
    RunKind.FOOT_TRACK -> if (doc == 3) Ground.ROUTE else Ground.TRACK
    RunKind.CYCLE_TRACK -> Ground.TRACK
    RunKind.VEHICLE_TRACK -> Ground.VEHICLE_TRACK
    RunKind.ROAD_UNMETALLED, RunKind.ROAD_METALLED, RunKind.ROAD_SEALED -> Ground.ROAD
    RunKind.HIGHWAY, RunKind.MOTORWAY -> Ground.HIGHWAY
    RunKind.FERRY -> Ground.FERRY
    null -> Ground.OTHER
}

/** A stretch of a leg drawn one way: dashed when [straight], faded when [closed]. */
data class LegStroke(val straight: Boolean, val closed: Boolean, val points: List<Pt>)

/**
 * The leg as the map draws it. Off the network is straight, like a straight leg; runs next to each
 * other that draw alike are one stroke, so a leg of many short edges is not many lines.
 */
fun Leg.strokes(): List<LegStroke> {
    if (!runsFit) return listOf(LegStroke(mode == LegMode.STRAIGHT, false, points))
    val out = mutableListOf<LegStroke>()
    var from = runs.first().start
    runs.forEachIndexed { i, r ->
        val straight = r.kind == RunKind.OFF.code
        val closed = r.closed && !straight
        val next = runs.getOrNull(i + 1)
        if (next != null && (next.kind == RunKind.OFF.code) == straight && (next.closed && !straight) == closed) return@forEachIndexed
        val to = (next?.start ?: points.lastIndex).coerceIn(0, points.lastIndex)
        val start = from.coerceIn(0, points.lastIndex)
        out += LegStroke(straight, closed, points.subList(start, maxOf(to, start + 1).coerceAtMost(points.lastIndex) + 1))
        from = to
    }
    return out
}

/** Metres of this leg along a mapped line: a network leg's runs off the network are not. */
val Leg.followedMetres: Double get() = when {
    runs.isNotEmpty() -> runs.sumOf { it.metres }.takeIf { it > 0 }?.let { length * onNetwork / it } ?: 0.0
    mode == LegMode.FOLLOWS_LINE -> length
    else -> 0.0
}

/** Runs of one [ground], open or [closed], over one leg or a whole plan: metres, and names longest first. */
data class GroundShare(val ground: Ground, val closed: Boolean, val metres: Double, val names: List<String>)

/** [legs]' runs by what they run over, longest first. Legs the network did not route are left out. */
fun groundShares(legs: List<Leg>): List<GroundShare> =
    legs.flatMap { it.runs }.groupBy { it.ground to (it.closed && it.ground != Ground.OFF) }.map { (key, runs) ->
        val names = runs.filter { it.name != null }.groupBy { it.name!! }.mapValues { (_, r) -> r.sumOf { it.metres } }
            .entries.sortedByDescending { it.value }.map { it.key }
        GroundShare(key.first, key.second, runs.sumOf { it.metres }, names)
    }.sortedByDescending { it.metres }

/**
 * Metres of a plan by what they run over, scaled to the legs' own lengths. A followed leg with no runs
 * went along DOC tracks; a straight leg is [Ground.OFF]; an imported leg is nobody's to sort and is left out.
 */
fun groundMetres(legs: List<Leg>): Map<Ground, Double> = buildMap<Ground, Double> {
    fun add(g: Ground, m: Double) { put(g, (get(g) ?: 0.0) + m) }
    legs.forEach { leg ->
        when {
            leg.runs.isNotEmpty() -> {
                val total = leg.runs.sumOf { it.metres }.takeIf { it > 0 } ?: return@forEach
                leg.runs.forEach { add(it.ground, leg.length * it.metres / total) }
            }
            leg.mode == LegMode.FOLLOWS_LINE -> add(Ground.TRACK, leg.length)
            leg.mode == LegMode.STRAIGHT -> add(Ground.OFF, leg.length)
            else -> Unit
        }
    }
}
