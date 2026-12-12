package nz.bushline.app.sample

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SampleLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = 1_790_000_000_000L
    private val mine = SavedPlace("mine", "My pin", Pt(-41.0, 173.0), createdMillis = 1)

    @Test fun everySampleSaysSoAndCanBeTakenOutAgainLeavingTheUsersOwn() {
        val routes = SampleLibrary.routes(null, now) { _, _ -> emptyList() }
        val f = SampleLibrary.merge(LibraryFile(places = listOf(mine)), routes, SampleLibrary.places(now), SampleLibrary.layers("board.png"))
        val names = f.routes.map { it.name } + f.places.filter { it.id != "mine" }.map { it.name } + f.layers.map { it.name }
        assertTrue(names.all { it.endsWith("(sample)") })
        assertEquals(listOf(4, 5, 2), listOf(f.routes.size, f.places.size, f.layers.size))
        assertTrue(f.routes.all { it.length > 1_000 })
        assertEquals(f, SampleLibrary.merge(f, routes, SampleLibrary.places(now), SampleLibrary.layers("board.png")))
        assertEquals(LibraryFile(places = listOf(mine)), SampleLibrary.clear(f))
    }

    @Test fun walksAreJournalsTheLibraryReadsWithTheirGapKept() = runBlocking {
        val recordings = tmp.newFolder("recordings")
        SampleLibrary.writeWalks(recordings, SampleLibrary.routes(null, now) { _, _ -> emptyList() }, now)
        val store = LibraryStore(tmp.newFolder("library"), recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { null }
        store.rescanWalks().join()
        val walks = store.walks.value
        assertEquals(2, walks.size)
        assertTrue(walks.all { it.title.endsWith("(sample)") && it.finished && it.distance > 1_000 })
        assertEquals(listOf(1, 2), walks.sortedByDescending { it.startedMillis }.map { it.runCount })
        assertEquals(listOf(1, 2), walks.sortedByDescending { it.startedMillis }.map { store.open(it).runs.size })
        SampleLibrary.clearWalks(recordings)
        assertEquals(0, recordings.listFiles()!!.size)
    }

    @Test fun resamplingKeepsBothEndsAndSpacing() {
        val line = listOf(nz.bushline.shared.geo.LatLon(-41.0, 173.0), nz.bushline.shared.geo.LatLon(-41.0, 173.01))
        val pts = SampleLibrary.resample(line, 20.0)
        assertEquals(line.first(), pts.first())
        assertEquals(line.last(), pts.last())
        assertTrue(pts.size in 40..45)
    }
}
