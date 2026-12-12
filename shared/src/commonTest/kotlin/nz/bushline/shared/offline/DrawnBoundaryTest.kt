package nz.bushline.shared.offline

import nz.bushline.shared.tileapi.Point
import kotlin.test.*

class DrawnBoundaryTest {
    private val a = Point(170.0, -43.0)
    private val b = Point(170.1, -43.0)
    private val c = Point(170.1, -43.1)
    private val d = Point(170.0, -43.1)

    @Test fun surfaceMatchesASphericalLatitudeBandAtBothWalkingAndRegionalScales() {
        val rad = kotlin.math.PI / 180
        for ((lat, step) in listOf(-41.0 to .00003, -47.0 to 2.0, 0.0 to .1, 56.0 to 6.0)) {
            val ring = listOf(Point(170.0, lat), Point(170.0 + step, lat),
                Point(170.0 + step, lat + step), Point(170.0, lat + step))
            val wanted = 6371.0088 * 6371.0088 * (step * rad) *
                (kotlin.math.sin((lat + step) * rad) - kotlin.math.sin(lat * rad))
            val area = AreaGeometry.size(ring).areaKm2
            assertEquals(wanted, area, wanted * 1e-8)
            assertEquals(area, AreaGeometry.size(ring.reversed()).areaKm2, wanted * 1e-9)
            val draft = DrawnBoundary.from(ring)
            assertNull(draft.problem)
            assertFalse(draft.canUndo)
            assertEquals(ring, draft.remove(1).undo().points)
        }
    }

    @Test fun concaveRingsAreValidAndClosingEdgeMustNotCrossOrTouch() {
        val pocket = Point(170.02, -43.05)
        assertNull(DrawnBoundary.validate(listOf(a, b, c, pocket, d)))
        assertNull(DrawnBoundary.validate(listOf(a, b, c, pocket, d).reversed()))
        assertEquals(DrawnBoundary.Problem.CROSSED, DrawnBoundary.validate(listOf(a, b, d, c)))
        assertEquals(DrawnBoundary.Problem.CROSSED, DrawnBoundary.validate(listOf(a, b, c, Point(170.05, a.lat), d)))
        assertEquals(DrawnBoundary.Problem.TOO_FEW, DrawnBoundary.validate(listOf(a, b)))
        assertEquals(DrawnBoundary.Problem.TOO_SMALL, DrawnBoundary.validate(listOf(a, b, Point(170.05, a.lat))))
        assertEquals(DrawnBoundary.Problem.DATELINE, DrawnBoundary.validate(listOf(a, b, Point(-179.0, -44.0))))
    }

    @Test fun editsAreReversibleAndChangingACornerDropsAnOldRedo() {
        val triangle = DrawnBoundary().add(a).add(b).add(c)
        assertNull(triangle.problem)
        assertSame(triangle, triangle.add(a))
        val shape = triangle.add(d)
        assertEquals(shape.points, shape.undo().redo().points)
        val moved = shape.move(1, a)
        assertEquals(DrawnBoundary.Problem.CROSSED, moved.problem)
        assertEquals(shape.points, moved.undo().points)
        assertFalse(moved.undo().remove(3).canRedo)
        assertEquals(triangle.points, shape.remove(3).points)
    }

    @Test fun unusualShapesNearTheDatelineAreMeasurableAndHistoryIsBounded() {
        val thin = listOf(Point(179.0, -40.0), Point(179.99, -40.0), Point(179.99, -40.2))
        assertNull(DrawnBoundary.validate(thin))
        assertTrue(AreaGeometry.size(thin).areaKm2 > 0)
        var sketch = DrawnBoundary()
        repeat(100) { sketch = sketch.add(Point(170.0 + it * 0.01, -40.0)) }
        assertTrue(sketch.full)
        repeat(100) { sketch = sketch.move(0, Point(169.0, -40.0 + it * .01)) }
        repeat(DrawnBoundary.LIMIT) { sketch = sketch.undo() }
        assertFalse(sketch.canUndo)
    }
}
