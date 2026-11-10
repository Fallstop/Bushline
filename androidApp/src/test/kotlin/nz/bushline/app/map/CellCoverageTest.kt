package nz.bushline.app.map

import nz.bushline.shared.geo.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class CellCoverageTest {
    private fun index(id: String, cells: List<TestRelease.TestCell>) = TestRelease.layer(
        id, "raster", 8, 13,
        listOf(TestRelease.source("south", "Southern survey", "South Council"),
            TestRelease.source("north", "Northern survey", "North Council")), cells,
    )

    @Test fun cachedGeometryMatchesOriginalProjectionAcrossViewsAndSharedEdges() {
        val index = index("coverage-grid", (1000..1010).flatMap { x ->
            (630..645).map { y -> TestRelease.TestCell(10, x, y, listOf(if (y < 638) "north" else "south")) }
        })
        val random = Random(7481)
        val views = List(40) {
            val west = 170.0 + random.nextDouble() * 6
            val south = -45.0 + random.nextDouble() * 7
            BoundingBox(west, south, west + random.nextDouble() * 2 + .001, south + random.nextDouble() + .001)
        } + index.cells.take(5).map { ReleaseSources.cellBounds(10, it.x, it.y) }
        val coverage = CellCoverage(index)
        for (view in views) {
            val intersecting = index.cells.filter { ReleaseSources.cellBounds(10, it.x, it.y).intersects(view) }
            assertEquals(intersecting.size, coverage.count(view))
            assertEquals(intersecting.flatMap { it.sourceIds }.toSet(), coverage.sourceIds(view))
        }
        assertEquals(index.cells.sumOf { ReleaseSources.cellAreaKm2(10, it.y) }, coverage.areaKm2, 0.0)
    }

    @Test fun cellEdgeContactAndSourceOrderStayUnchanged() {
        val index = index("coverage-edge", listOf(
            TestRelease.TestCell(10, 1004, 639, listOf("north")),
            TestRelease.TestCell(10, 1005, 639, listOf("south", "north")),
        ))
        val first = ReleaseSources.cellBounds(10, 1004, 639)
        assertEquals(2, ReleaseSources.cellsInView(index, first))
        assertEquals(listOf("south", "north"), ReleaseSources.inView(index, first, 12.0)!!.map { it.id })
        assertEquals(listOf("South Council", "North Council"),
            ReleaseSources.inView(index, first, 12.0)!!.flatMap { it.licensors })
    }

    @Test fun newVerifiedIndexIdentityReplacesGeometryForSameReleaseAndLayer() {
        val first = index("coverage-change", listOf(TestRelease.TestCell(10, 1004, 639, listOf("north"))))
        val next = index("coverage-change", listOf(TestRelease.TestCell(10, 1010, 642, listOf("south")))).let { changed ->
            changed.copy(layer = changed.layer.copy(index = changed.layer.index.copy(
                blob = changed.layer.index.blob.copy(sha256 = "b".repeat(64)))))
        }
        val view = ReleaseSources.cellBounds(10, 1004, 639)
        ReleaseSources.prepare(TestRelease.of(first))
        assertEquals(listOf("north"), ReleaseSources.inView(first, view, 12.0)!!.map { it.id })
        ReleaseSources.prepare(TestRelease.of(next))
        assertEquals(0, ReleaseSources.cellsInView(next, view))
        assertEquals(emptyList<String>(), ReleaseSources.inView(next, view, 12.0)!!.map { it.id })
        assertEquals(ReleaseSources.cellAreaKm2(10, 642), ReleaseSources.areaKm2(next), 0.0)
    }
}
