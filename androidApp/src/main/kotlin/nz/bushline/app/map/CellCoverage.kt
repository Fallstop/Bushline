package nz.bushline.app.map

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.tileapi.CellIndex

/** Immutable geometry shared by credits and layer facts; repeated views do no projection work. */
internal class CellCoverage(index: CellIndex) {
    private data class Cell(val bounds: BoundingBox, val sources: List<String>)

    private val cells = index.cells.map { cell ->
        Cell(ReleaseSources.cellBounds(index.layer.cellZoom, cell.x, cell.y), cell.sourceIds)
    }
    val areaKm2: Double = run {
        val rows = HashMap<Int, Double>()
        index.cells.sumOf { cell -> rows.getOrPut(cell.y) { ReleaseSources.cellAreaKm2(index.layer.cellZoom, cell.y) } }
    }

    fun sourceIds(view: BoundingBox): Set<String> = buildSet {
        cells.forEach { if (it.bounds.intersects(view)) addAll(it.sources) }
    }

    fun count(view: BoundingBox): Int = cells.count { it.bounds.intersects(view) }
}
