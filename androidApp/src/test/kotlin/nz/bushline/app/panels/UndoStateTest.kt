package nz.bushline.app.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UndoStateTest {
    private val log = mutableListOf<String>()
    private fun pending(id: String) = Pending(id, "Deleted $id", commit = { log += "commit $id" }, restore = { log += "restore $id" })

    @Test fun undoRestoresWithoutDeleting() {
        val u = UndoState()
        u.offer(pending("a"))
        u.undo()
        assertEquals(listOf("restore a"), log)
        assertNull(u.pending)
        assertEquals(emptySet<String>(), u.gone)
    }

    @Test fun aSecondDeletionFinishesTheFirstAndFinishingHidesForGood() {
        val u = UndoState()
        u.offer(pending("a"))
        u.offer(pending("b"))
        assertEquals(listOf("commit a"), log)
        assertEquals("b", u.pending?.id)
        u.finish()
        u.finish()
        assertEquals(listOf("commit a", "commit b"), log)
        assertEquals(setOf("a", "b"), u.gone)
    }
}
