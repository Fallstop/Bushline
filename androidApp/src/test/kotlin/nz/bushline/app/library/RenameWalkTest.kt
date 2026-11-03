package nz.bushline.app.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RenameWalkTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun walk(dir: File, id: String) = SessionJournal(File(dir, "$id.btrack"), JournalBatch()).use { j ->
        fun at(s: Long) = ClockReading("boot", s * 1_000_000_000L, 1_790_000_000_000L + s * 1000)
        j.append(SessionRecord(0, RecordKind.START, at(1), id), durable = false)
        j.append(SessionRecord(1, RecordKind.FIX, at(2), id, fix = PositionFix(-41.0, 173.0, at(2), "gps", false, 5.0)), durable = false)
        j.append(SessionRecord(2, RecordKind.STOP, at(3), id), durable = true)
    }

    @Test fun renamingWritesTheTitleBesideTheJournalAndRefusesBadInput() = runBlocking {
        val recordings = tmp.newFolder("recordings")
        walk(recordings, "w1")
        val store = LibraryStore(tmp.newFolder("library"), recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        store.rescanWalks().join()
        assertEquals("Walk", store.walks.value.single().title)

        store.renameWalk("w1", "  Morning\nloop ").join()
        assertEquals("Morning loop", store.walks.value.single().title)
        assertEquals("Morning loop", File(recordings, "w1.title").readText())

        store.renameWalk("w1", "   ").join()
        store.renameWalk("../w1", "Escaped").join()
        assertEquals("Morning loop", store.walks.value.single().title)
        assertFalse(File(tmp.root, "w1.title").exists())

        store.rescanWalks().join()
        assertEquals("Morning loop", store.walks.value.single().title)

        // A rename saved as the page closes can arrive after the delete.
        store.deleteWalk("w1").join()
        store.renameWalk("w1", "Too late").join()
        assertEquals(emptyList<String>(), recordings.list()!!.toList())
    }
}
