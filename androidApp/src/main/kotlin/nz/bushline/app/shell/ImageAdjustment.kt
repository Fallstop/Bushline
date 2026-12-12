package nz.bushline.app.shell

import androidx.compose.runtime.*
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.UserLayer
import nz.bushline.app.library.validImageCorners

/** A preview changes only MapLibre's source. One completed drag is one undo.
 * The saved layer is untouched until a successful explicit Save. */
@Stable
class ImageAdjustment(val layer: UserLayer) {
    private val original = layer.corners.map { it.latLon }
    var points by mutableStateOf(original)
        private set
    private val past = mutableStateListOf<List<LatLon>>()
    private var start: List<LatLon>? = null
    var selected by mutableIntStateOf(-1)
        private set
    var entry by mutableStateOf("")
        private set

    fun typeCoordinates(value: String) {
        entry = value
        invalid = false
    }
    var invalid by mutableStateOf(false)
        private set
    var missing by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var saveFailed by mutableStateOf(false)
    val changed get() = points != original
    val canUndo get() = past.isNotEmpty()

    fun bounds(): BoundingBox {
        val box = checkNotNull(BoundingBox.around(points))
        return box.expandedBy(maxOf(box.east - box.west, box.north - box.south) * .08)
    }

    fun select(i: Int) {
        if (saving) return
        selected = i
        entry = if (i < 0) "" else Exchange.coordinates(points[i])
        invalid = false
    }

    fun move(i: Int, point: LatLon): Boolean {
        if (saving) return false
        val proposed = points.toMutableList().also { it[i] = point }
        invalid = !validImageCorners(proposed)
        if (invalid) return false
        if (points != proposed) {
            if (start == null) push(points)
            points = proposed
            saveFailed = false
        }
        return true
    }

    fun beginDrag() {
        if (saving) return
        select(-1)
        start = points
    }

    fun endDrag(cancelled: Boolean = false) {
        val before = start ?: return
        start = null
        if (cancelled) points = before else if (points != before) push(before)
        invalid = false
    }

    fun undo() {
        if (saving || past.isEmpty()) return
        select(-1)
        points = past.removeAt(past.lastIndex)
    }

    fun reset() {
        if (saving) return
        select(-1)
        if (changed) push(points)
        points = original
    }

    private fun push(snapshot: List<LatLon>) {
        if (past.size >= 32) past.removeAt(0)
        past.add(snapshot)
    }
}
