package nz.bushline.app.shell

import nz.bushline.shared.format.Units
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.plan.Ground
import nz.bushline.shared.plan.GroundShare
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.RunKind
import nz.bushline.shared.plan.ground
import nz.bushline.shared.plan.groundMetres
import nz.bushline.shared.plan.groundShares
import kotlin.math.roundToInt

/**
 * What legs the walking network routed run over, in plain words. Legs it did not route (straight,
 * imported, along DOC's lines alone, or saved before it) keep the wording they always had.
 */
object LegText {
    private fun word(g: Ground) = when (g) {
        Ground.TRACK -> "track"
        Ground.ROUTE -> "route"
        Ground.VEHICLE_TRACK -> "vehicle track"
        Ground.ROAD -> "road"
        Ground.HIGHWAY -> "state highway"
        Ground.FERRY -> "ferry"
        Ground.OTHER -> "other line"
        Ground.OFF -> "straight"
    }

    private fun phrase(g: Ground) = when (g) {
        Ground.FERRY -> "by ferry"
        Ground.HIGHWAY -> "on state highways"
        else -> "on ${word(g)}s"
    }

    /** Names worth reading: a few tracks, but no list of streets through a town. */
    private fun names(s: GroundShare): String {
        val n = s.names
        if (n.isEmpty() || s.ground == Ground.OFF || (s.ground in ROADS && n.size > 2)) return ""
        return " (" + (if (n.size <= 2) n.joinToString(", ") else "${n[0]}, ${n[1]} and ${n.size - 2} more") + ")"
    }

    private val ROADS = setOf(Ground.ROAD, Ground.HIGHWAY)

    private fun part(s: GroundShare) = (if (s.closed) "closed " else "") + word(s.ground) + names(s)

    /**
     * "3.40 km track (Round the Mountain Track)", or for a leg over several kinds of line, longest first:
     * "4.10 km: 2.20 km track (Round the Mountain Track), 1.10 km road (Ohakune Mountain Road), 140 m straight".
     * Null for a leg with no runs.
     */
    fun leg(leg: Leg): String? {
        if (leg.runs.isEmpty()) return null
        val shares = groundShares(listOf(leg)).filter { it.metres >= 1.0 }.ifEmpty { groundShares(listOf(leg)).take(1) }
        val total = Units.distance(leg.length)
        return shares.singleOrNull()?.let { "$total ${part(it)}" }
            ?: "$total: " + shares.joinToString(", ") { "${Units.distance(it.metres)} ${part(it)}" }
    }

    /**
     * "62% on tracks, 30% on roads": the two kinds of line most of a plan runs over, or "all on roads".
     * Null when nothing in [legs] was routed by the network, so those plans keep their old summary, or
     * when nothing is on a line at all.
     */
    fun share(legs: List<Leg>): String? {
        if (legs.none { it.runs.isNotEmpty() }) return null
        val length = RoutePlanner.length(legs).takeIf { it > 0 } ?: return null
        val on = groundMetres(legs).filterKeys { it != Ground.OFF }.entries.sortedByDescending { it.value }
        on.firstOrNull()?.takeIf { it.value / length >= 0.995 }?.let { return "all ${phrase(it.key)}" }
        return on.map { (it.value / length * 100).roundToInt() to it.key }.filter { it.first >= 1 }.take(2)
            .joinToString(", ") { (pct, g) -> "$pct% ${phrase(g)}" }.ifEmpty { null }
    }

    const val DASHED_LEGS = "Dashed legs are straight lines, not tracks. Check the ground before you go."

    /**
     * One line for each thing in [legs] that changes what a tramper does, only when it applies. [straightLegs]
     * is whether a straight leg (not a gap in a file) is drawn. The dashed note comes first, as it always has.
     */
    fun notes(legs: List<Leg>, straightLegs: Boolean, dashed: Boolean = true): List<String> {
        val runs = legs.flatMap { it.runs }.filter { it.metres >= 1.0 }
        val off = runs.any { it.kind == RunKind.OFF.code }
        return listOfNotNull(
            when {
                !dashed -> null
                off -> "Dashed stretches are straight lines, not tracks. Check the ground before you go."
                straightLegs -> DASHED_LEGS
                else -> null
            },
            ROUTE.takeIf { runs.any { it.ground == Ground.ROUTE } },
            VEHICLE.takeIf { runs.any { it.ground == Ground.VEHICLE_TRACK } },
            if (legs.any { it.mode == LegMode.IMPORTED && it.runs.any { r -> r.closed } })
                "The GPX marks a section as closed. Check current access before you go."
            else CLOSED.takeIf { runs.any { it.closed && it.ground != Ground.OFF } },
        )
    }

    const val ROUTE = "Routes are unformed: poles or cairns at most, and backcountry skills needed."
    const val VEHICLE = "Vehicle tracks are mostly farm and forestry tracks; the map can't say whether you may use them."
    const val CLOSED = "Closed stretches were closed in DOC's data; they are used only where an open way is far longer. Check with DOC before you go."

    /**
     * The straight stretches of [legs] in walking order, in metres: straight legs, and the straight runs inside
     * routed ones, joined where they meet. A gap between a file's lines ends a stretch; it is not walked.
     */
    fun straightStretches(legs: List<Leg>): List<Double> {
        val out = mutableListOf<Double>()
        var open = 0.0
        fun close() { if (open > 0) out += open; open = 0.0 }
        legs.forEachIndexed { i, leg ->
            when {
                RoutePlanner.isGap(legs, i) -> close()
                leg.mode == LegMode.STRAIGHT -> open += leg.length
                leg.runs.isNotEmpty() -> {
                    val total = leg.runs.sumOf { it.metres }.takeIf { it > 0 } ?: return@forEachIndexed close()
                    leg.runs.forEach { r -> if (r.ground == Ground.OFF) open += leg.length * r.metres / total else close() }
                }
                else -> close()
            }
        }
        close()
        return out
    }

    /**
     * Metres with no track at all: only straight stretches longer than [STUB_METRES]. Shorter ones join a tapped
     * point to the nearest line, as the router does within that distance, and the map already draws them dashed.
     */
    fun tracklessMetres(legs: List<Leg>): Double = straightStretches(legs).filter { it > STUB_METRES }.sum()

    /** "1.10 km with no track", or null when every straight stretch is a short join onto a line. */
    fun trackless(legs: List<Leg>): String? = tracklessMetres(legs).takeIf { it > 0 }?.let { "${Units.distance(it)} with no track" }

    fun warning(legs: List<Leg>): String? = listOfNotNull(
        "Section marked closed".takeIf { legs.any { leg -> leg.runs.any { it.closed } } },
        trackless(legs),
    ).joinToString(" · ").ifEmpty { null }

    /** Only the part being followed, including when walking it in reverse. */
    fun warning(section: SectionDefinition): String? {
        if (section.marks.isEmpty()) return null
        var closed = false
        var straight = 0.0
        for (span in section.marks) {
            if (span.start >= section.endMetres) break
            val metres = minOf(span.end, section.endMetres) - maxOf(span.start, section.startMetres)
            if (metres <= 0) continue
            if (span.closed) closed = true
            if (span.straight && metres > STUB_METRES) straight += metres
        }
        return listOfNotNull("Section marked closed".takeIf { closed },
            straight.takeIf { it > 0 }?.let { "${Units.distance(it)} with no track" }).joinToString(" · ").ifEmpty { null }
    }

    const val STUB_METRES = 250.0

    /** Whether [legs] has a straight leg that is a leg, not a gap between two lines from a file. */
    fun straightLegs(legs: List<Leg>): Boolean = legs.indices.any { legs[it].mode == LegMode.STRAIGHT && !RoutePlanner.isGap(legs, it) }
}
