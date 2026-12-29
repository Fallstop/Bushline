package nz.bushline.app.shell

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon

/** A tapped number selects its point. Moving or inserting then consumes one map tap or search result. */
data class PointEdit(val index: Int, val action: Action = Action.Select) {
    enum class Action { Select, Move, InsertAfter }
}

/** History contains only changed waypoints, never the route geometry or a chain of old drafts. */
sealed interface PlanChange {
    data class Point(val at: LatLon, val name: String?)
    /** A removed or inserted point carries the approach leg with it (the first leg at point 0), and which end a point on its own was. */
    data class Change(val index: Int, val before: Point?, val after: Point?, val approach: Boolean? = null,
                      val arriving: Boolean = false) : PlanChange
    data class LegMode(val index: Int, val before: Boolean?, val after: Boolean?) : PlanChange
    data class Title(val before: String, val after: String) : PlanChange
    data object Toggle : PlanChange
    data object Reverse : PlanChange
}

private const val HISTORY = 64

/** What a point taken from the phone's position is called. */
const val YOUR_POSITION = "Your position"

private fun PlanDraft.pointAt(i: Int) = points.getOrNull(i)?.let { PlanChange.Point(it, pointNames[i]) }

private fun PlanDraft.applied(change: PlanChange, backwards: Boolean = false): PlanDraft {
    when (change) {
        PlanChange.Reverse -> return copy(points = points.reversed(), reversed = !reversed,
            pointNames = pointNames.mapKeys { points.lastIndex - it.key },
            legModes = legModes.mapKeys { points.lastIndex - 1 - it.key }, editing = null,
            naming = naming?.let { if (it < 0) it else points.lastIndex - it })
        PlanChange.Toggle -> return copy(follow = !follow, editing = null)
        is PlanChange.LegMode -> {
            val mode = if (backwards) change.before else change.after
            val modes = if (mode == null) legModes - change.index else legModes + (change.index to mode)
            return copy(legModes = modes, editing = null)
        }
        is PlanChange.Title -> return copy(name = if (backwards) change.before else change.after, editing = null)
        is PlanChange.Change -> Unit
    }
    val i = change.index
    val old = if (backwards) change.after else change.before
    val new = if (backwards) change.before else change.after
    val positions = points.toMutableList()
    if (old != null) positions.removeAt(i)
    if (new != null) positions.add(i, new.at)
    val shift = positions.size - points.size
    val labels = buildMap {
        for ((k, label) in pointNames) {
            if (k < i) put(k, label)
            else if (k > i || old == null) put(k + shift, label)
        }
        new?.name?.let { put(i, it) }
    }
    val modes = if (shift == 0 || (legModes.isEmpty() && change.approach == null)) legModes else buildMap {
        val approach = (i - 1).coerceAtLeast(0)
        for ((leg, setting) in legModes) {
            if (leg < approach) put(leg, setting)
            else if (shift > 0 || leg > approach) put(leg + shift, setting)
        }
        if (shift > 0 && change.approach != null) put(approach, change.approach)
    }
    val end = when {
        positions.size > 1 -> false
        positions.isEmpty() || shift == 0 -> arriving
        backwards -> change.arriving
        // Of two points one is left, which stays the end that it was. Put back by Redo, it is as Undo left it.
        else -> if (old != null) i == 0 else arriving
    }
    val typing = when {
        naming == null || naming < i || shift == 0 -> naming
        shift < 0 && naming == i -> null
        else -> naming + shift
    }
    return copy(points = positions, pointNames = labels, legModes = modes, editing = null, naming = typing, arriving = end)
}

private fun PlanDraft.changed(change: PlanChange) =
    applied(change).copy(undo = undo.takeLast(HISTORY - 1) + change, redo = emptyList())

fun PlanDraft.undoEdit(): PlanDraft {
    val change = undo.lastOrNull() ?: return this
    return applied(change, backwards = true).copy(undo = undo.dropLast(1), redo = redo + change)
}

fun PlanDraft.redoEdit(): PlanDraft {
    val change = redo.lastOrNull() ?: return this
    return applied(change).copy(undo = undo + change, redo = redo.dropLast(1))
}

fun PlanDraft.removePoint(i: Int): PlanDraft {
    val before = pointAt(i) ?: return this
    if (i in PlanMath.pinned(this)) return this
    return changed(PlanChange.Change(i, before, null, legModes[(i - 1).coerceAtLeast(0)], arriving))
}

/** A new point must never split the geometry or a break between segments from a GPX file. */
fun PlanDraft.canInsertAfter(i: Int, pinned: Set<Int> = PlanMath.pinned(this)): Boolean {
    if (i !in points.indices) return false
    if (i == points.lastIndex) return true
    return i !in pinned || i + 1 !in pinned
}

fun PlanDraft.put(at: LatLon, name: String? = null): PlanDraft {
    val edit = editing
    val i = when (edit?.action) {
        PointEdit.Action.Move -> edit.index.takeIf { it in points.indices && it !in PlanMath.pinned(this) } ?: return this
        PointEdit.Action.InsertAfter -> if (canInsertAfter(edit.index)) edit.index + 1 else return this
        else -> if (arriving) 0 else points.size
    }
    val before = if (edit?.action == PointEdit.Action.Move) pointAt(i) else null
    if (before?.at == at || points.getOrNull(i - 1) == at || points.getOrNull(if (before != null) i + 1 else i) == at)
        return copy(editing = null)
    // Splitting an explicit leg gives the same setting to both halves.
    val mode = if (before == null) legModes[i - 1] else null
    // The first point of a new plan is its start, whatever the one before was.
    val plan = if (points.isEmpty()) copy(arriving = false) else this
    return plan.changed(PlanChange.Change(i, before, PlanChange.Point(at, name?.takeIf { it.isNotBlank() }), mode, plan.arriving))
        .let { if (showsBothEnds(name)) it.copy(initialFit = BoundingBox.around(it.points)?.frame(it.points)) else it }
}

/**
 * The next point, called [name], is shown together with the first. The other end of a plan begun from a place, or the
 * walker's position, can be far from what the map shows. A plan drawn by hand leaves the map under the finger.
 */
fun PlanDraft.showsBothEnds(name: String?): Boolean = points.size == 1 && !measuring &&
    editing?.action != PointEdit.Action.Move && (begunFrom.isNotEmpty() || name == YOUR_POSITION)

/** Whether closing would lose something. A name still being typed counts, as it is not in the draft yet. */
val PlanDraft.hasChanges: Boolean get() = naming != null || !sameDraft(this, opened)

/** The next point is the other end of this one, so the page says which end it is. A measurement has neither. */
val PlanDraft.hasOneEnd: Boolean get() = points.size == 1 && !measuring && editing == null

/** Nothing says yet where the plan starts. */
val PlanDraft.needsStart: Boolean get() = points.isEmpty() || (arriving && editing == null)

/** What Undo took back belongs to the other end, so Redo ends here as after any edit. */
fun PlanDraft.setArriving(on: Boolean): PlanDraft = if (hasOneEnd && on != arriving) copy(arriving = on, redo = emptyList()) else this

/** "From Mueller Hut", or "To" it. The app itself names pins "Near Mueller Hut" or "On Hooker Valley Track", and a point tapped on the map has only its number. */
fun PlanDraft.endTitle(): String {
    val pin = begunFrom.lastOrNull() as? Route.Pin
    val name = pointNames[0] ?: if (pin != null && isBeside(pin.at)) "dropped pin" else "point 1"
    val end = if (name == YOUR_POSITION || name.startsWith("Near ") || name.startsWith("Where I was"))
        name.replaceFirstChar(Char::lowercase) else name.removePrefix("On ")
    return (if (arriving) "To " else "From ") + end
}

/**
 * A hut's point may have been moved this far onto its track, and one placed there again lands on the same spot.
 * The metre is for the network, which measures a little differently.
 */
private fun PlanDraft.isBeside(at: LatLon) = Geodesy.distance(points.single(), at) <= PlanMath.HUT_SNAP_METRES + 1

/** The only point is where the phone is. One taken from there stays that when the walker goes on, so its name counts too. */
fun PlanDraft.isAt(position: LatLon): Boolean = pointNames[0] == YOUR_POSITION || isBeside(position)

/** [at] is the only point once more, which cannot be the other end too. */
fun PlanDraft.isOnly(at: LatLon, name: String?): Boolean =
    hasOneEnd && (at == points.single() || (name != null && (name == pointNames[0] || name == YOUR_POSITION) && isBeside(at)))

fun PlanDraft.reverseRoute(): PlanDraft =
    if (points.size < 2 || PlanMath.pinned(this).isNotEmpty()) this else changed(PlanChange.Reverse)

fun PlanDraft.closeLoop(): PlanDraft =
    if (points.size < 2 || points.first() == points.last()) this else copy(editing = null).put(points.first(), pointNames[0])

fun PlanDraft.follows(leg: Int): Boolean = legModes[leg] ?: follow

/** A point between two straight legs can be placed exactly. Either routed neighbour needs snapping. */
fun PlanDraft.snapForEdit(): Boolean {
    val edit = editing ?: return follow
    val i = edit.index
    return when (edit.action) {
        PointEdit.Action.Move -> (i > 0 && follows(i - 1)) || (i < points.lastIndex && follows(i)) ||
            (points.size == 1 && follow)
        PointEdit.Action.InsertAfter -> follows(i)
        PointEdit.Action.Select -> follow
    }
}

fun PlanDraft.setLegMode(leg: Int, mode: Boolean?): PlanDraft {
    if (leg !in 0 until points.lastIndex || !canInsertAfter(leg) || legModes[leg] == mode) return this
    return changed(PlanChange.LegMode(leg, legModes[leg], mode))
}

fun PlanDraft.setFollow(on: Boolean) = if (on == follow) this else changed(PlanChange.Toggle)

fun PlanDraft.renamePoint(i: Int, text: String?): PlanDraft {
    val before = pointAt(i) ?: return this
    val after = before.copy(name = text?.trim()?.take(160)?.ifEmpty { null })
    return if (before == after) this else changed(PlanChange.Change(i, before, after))
}

fun PlanDraft.renamePlan(text: String): PlanDraft {
    val title = text.trim().take(160)
    return if (name == title) this else changed(PlanChange.Title(name, title))
}

/** The typing has ended, with a [title] or without. Its point may be gone by then. */
fun PlanDraft.named(title: String?): PlanDraft {
    val i = naming ?: return this
    return (if (title == null) this else if (i < 0) renamePlan(title) else renamePoint(i, title)).copy(naming = null)
}
