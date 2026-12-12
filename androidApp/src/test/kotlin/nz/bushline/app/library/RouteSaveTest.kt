package nz.bushline.app.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RouteSaveTest {
    @get:Rule val temp = TemporaryFolder()
    private val route = SavedRoute("one", "Track", listOf(Pt(-40.1, 175.0)), emptyList(), 100L, 101L)

    @Test fun earlySaveWaitsForLoadAndCannotOverwriteAnotherRevisionOrBringBackADeletedRoute() = runBlocking {
        val dir = temp.newFolder("library")
        val recordings = temp.newFolder("walks")
        val files = RouteFiles(dir)
        files.write(LibraryFile(routes = listOf(route)))
        fun store() = LibraryStore(dir, recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        val library = store()
        val early = async { library.saveRoute(route.copy(name = "collision"), null) }
        yield()
        assertFalse(early.isCompleted)
        library.start().join()
        assertEquals(RouteSave.CHANGED, early.await())
        val renamed = route.copy(name = "Spur", updatedMillis = 102)
        assertEquals(RouteSave.SAVED, library.saveRoute(renamed, 101))
        assertEquals(RouteSave.CHANGED, library.saveRoute(route.copy(name = "Stale edit"), 101))
        assertEquals(renamed, files.read().routes.single())
        val another = route.copy(id = "two")
        assertEquals(RouteSave.SAVED, library.saveRoute(another, null))
        assertEquals(listOf(renamed, another), files.read().routes)
        files.write(LibraryFile(routes = listOf(another)))
        val loaded = store().also { it.start().join() }
        assertEquals(RouteSave.CHANGED, loaded.saveRoute(renamed, 102))
        assertEquals(another, files.read().routes.single())
    }

    @Test fun readOnlyLibraryRefusesAPlanAndKeepsTheOldBytes() = runBlocking {
        val dir = temp.newFolder("library")
        val f = File(dir, "library.json").apply { writeText("incomplete file") }
        val library = LibraryStore(dir, temp.newFolder(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        library.start().join()
        assertEquals(RouteSave.FAILED, library.saveRoute(route, null))
        assertEquals("incomplete file", f.readText())
    }
}
