package nz.bushline.app.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import nz.bushline.app.shell.ImageAdjustment
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.UserLayer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageAdjustmentTest {
    @get:Rule val temp = TemporaryFolder()
    private val original = listOf(LatLon(-41.0, 174.0), LatLon(-41.0, 174.1), LatLon(-41.1, 174.1), LatLon(-41.1, 174.0))
    private val image = UserLayer("i", "Scan", UserLayer.Kind.IMAGE, file = "i.img", corners = original.map(Pt::of))
    private val moved = LatLon(-41.01, 173.99)
    private val adjusted = listOf(moved) + original.drop(1)

    @Test fun windingAllowsRotationAndPerspectiveButNeverAFold() {
        for (i in original.indices) assertTrue(validImageCorners(adjusted.drop(i) + adjusted.take(i)))
        assertFalse(validImageCorners(original.reversed()))
        assertFalse(validImageCorners(original.drop(1)))
        for (bad in listOf(original[1], original[2], LatLon(-41.09, 174.09), LatLon(-41.0, -179.9), LatLon(86.0, 174.0))) {
            assertFalse(validImageCorners(listOf(bad) + original.drop(1)))
        }
    }

    @Test fun oneDragIsOneUndoAndInterruptedDragsRestoreLastAcceptedPosition() {
        val fit = ImageAdjustment(image)
        fit.beginDrag()
        repeat(20) { assertTrue(fit.move(0, LatLon(-41.0, 174.0 - it * .001))) }
        assertTrue(fit.move(0, moved))
        assertFalse(fit.move(0, original[2]))
        assertTrue(fit.invalid)
        assertEquals(adjusted, fit.points)
        fit.endDrag()
        assertFalse(fit.invalid)
        fit.beginDrag()
        assertTrue(fit.move(0, original[0]))
        fit.endDrag(cancelled = true)
        assertEquals(adjusted, fit.points)
        assertTrue(fit.canUndo)
        fit.undo()
        assertFalse(fit.changed)
        assertFalse(fit.canUndo)
    }

    @Test fun typingAfterAnErrorAndUndoingAResetPreservePrecision() {
        val fit = ImageAdjustment(image)
        fit.select(0)
        assertEquals(original[0], Exchange.parse(fit.entry))
        assertFalse(fit.move(0, original.last()))
        fit.typeCoordinates("-41.01, 173.99")
        assertFalse(fit.invalid)
        assertTrue(fit.move(fit.selected, requireNotNull(Exchange.parse(fit.entry))))
        fit.reset()
        assertFalse(fit.changed)
        fit.undo()
        assertEquals(adjusted, fit.points)
        assertEquals(-1, fit.selected)
        fit.saving = true
        fit.reset()
        fit.undo()
        assertFalse(fit.move(0, original[0]))
        assertEquals(adjusted, fit.points)
        assertEquals(original, image.corners.map { it.latLon })
    }

    @Test fun savingTouchesOnlyCornersAndCannotOverwriteAnotherEditOrRecreateADeletedLayer() = runBlocking {
        val dir = temp.newFolder("library")
        val recordings = temp.newFolder("walks")
        val files = RouteFiles(dir)
        fun store() = LibraryStore(dir, recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        val renamed = image.copy(name = "Updated", opacity = .4f, visible = false)
        files.write(LibraryFile(layers = listOf(renamed)))
        val library = store().also { it.start().join() }
        assertFalse(library.alignImage(image.copy(file = "other.img"), adjusted))
        assertFalse(library.alignImage(image, adjusted.reversed()))
        assertTrue(library.alignImage(image, adjusted))
        assertFalse(library.alignImage(image, original))
        assertEquals(renamed.copy(corners = adjusted.map(Pt::of)), files.read().layers.single())
        files.write(LibraryFile())
        val empty = store().also { it.start().join() }
        assertFalse(empty.alignImage(image, adjusted))
        assertTrue(files.read().layers.isEmpty())
    }
}
