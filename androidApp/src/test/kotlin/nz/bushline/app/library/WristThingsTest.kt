package nz.bushline.app.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.gpx.GpxReader
import nz.bushline.shared.gpx.GpxResult
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WristWalk
import nz.bushline.shared.watch.saved
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** What comes from a watch is in the Library whole or not at all, and only once. */
class WristThingsTest {
    @get:Rule val temp = TemporaryFolder()
    @OptIn(ExperimentalCoroutinesApi::class) @Before fun main() = Dispatchers.setMain(Dispatchers.Unconfined)
    @OptIn(ExperimentalCoroutinesApi::class) @After fun noMain() = Dispatchers.resetMain()
    private val library by lazy { temp.newFolder("library") }
    private val recordings by lazy { temp.newFolder("recordings") }
    private val started = 1_766_900_000L
    private val id = "watch-1766900000"
    private val start = Nztm.forward(LatLon(-41.0, 173.0))

    /** A process that begins with what the last one left. */
    private fun store(disk: DurableFiles = DurableFiles(), active: String? = null) =
        LibraryStore(library, recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, disk) { active }.also { runBlocking { it.start().join() } }

    private fun walk(count: Int = 60, name: String = "Morning loop") = WristWalk(name, 100, 600, 0, 0, List(count) {
        WristWalk.Point(started + 5 + it * 10 + if (it >= 40) 3000 else 0, NztmPoint(start.easting + it * 12, start.northing + it % 3), if (it % 5 == 0) null else 300 + it, starts = it == 0 || it == 20 || it == 40)
    })
    private val route = WatchRoute("Ridge", 2000.0, 0.0, 0.0, 30.0, false, doubleArrayOf(start.easting, start.northing, start.easting + 2000, start.northing)).saved("watch-00000007", 5)

    private fun journal(id: String, at: Long) = SessionJournal(File(recordings, "$id.btrack"), JournalBatch()).use { j ->
        fun time(s: Long) = ClockReading("boot", s * 1_000_000_000L, (at + s) * 1000 + 250)
        j.append(SessionRecord(0, RecordKind.START, time(0), id), durable = false)
        j.append(SessionRecord(1, RecordKind.FIX, time(2), id, fix = PositionFix(-41.0, 173.0, time(2), "gps", false, 5.0)), durable = false)
        j.append(SessionRecord(2, RecordKind.STOP, time(3), id), durable = true)
    }
    private fun files() = recordings.list()!!.toSet() - "index"

    @Test fun aWalkIsAnOrdinaryFinishedOneWithItsOwnTimesHeightsAndGaps() = runBlocking {
        val store = store()
        assertTrue(store.takeWalk(started, walk()))
        assertEquals(setOf("$id.btrack", "$id.title"), files())
        for (item in listOf(store, store()).map { it.walks.value.single() }) {
            assertEquals(listOf(id, "Morning loop", true, started * 1000), listOf(item.id, item.title, item.finished, item.startedMillis))
            assertEquals((started + 595 + 3000) * 1000, item.endedMillis)
            assertEquals(listOf(20, 20, 20), item.runs.map { it.size })
            assertEquals(walk().points.map { it.time * 1000 }, item.runs.flatten().map { it.wallMillis })
            for ((given, kept) in walk().points zip item.runs.flatten()) Nztm.forward(kept.at).let {
                assertEquals(given.at.easting, it.easting, 0.01)
                assertEquals(given.at.northing, it.northing, 0.01)
            }
            // The Library's own way of sharing it finds nothing amiss.
            val gpx = (GpxReader.read(Exchange.recordingGpx(item).toByteArray()) as GpxResult.Read).file.lines.single()
            assertEquals(listOf(20, 20, 20), gpx.segments.map { it.size })
        }
    }

    @Test fun aLongWalkIsIndexedAsAnyOther() = runBlocking {
        val store = store()
        assertTrue(store.takeWalk(started, walk(3000)))
        val item = store.walks.value.single()
        assertNotNull(item.index)
        assertEquals(3000, store.open(item).fixCount)
    }

    @Test fun aProcessThatEndsAnywhereLeavesAllOfTheWalkOrNothing() = runBlocking {
        val whole = store().let { it.takeWalk(started, walk()); File(recordings, "$id.btrack").readBytes() }
        fun clear() = recordings.listFiles()!!.forEach { it.deleteRecursively() }
        // While the recording is written, with or without its title, and with the title half written.
        for (length in 0..whole.size step 97) for (title in listOf(null, "$id.title", "$id.title~tmp")) {
            clear()
            File(recordings, "$id.part").writeBytes(whole.copyOf(length))
            title?.let { File(recordings, it).writeText("Mor") }
            val next = store()
            assertEquals("$length $title", emptyList<Any>(), next.walks.value)
            assertTrue(next.takeWalk(started, walk()))
            assertEquals("Morning loop", next.walks.value.single().title)
            assertEquals(setOf("$id.btrack", "$id.title"), files())
            assertArrayEquals(whole, File(recordings, "$id.btrack").readBytes())
        }
        // At each change of a name on the disk, before and after it.
        for (fatal in 1..2) for (after in listOf(false, true)) {
            clear()
            var moves = 0
            val dying = store(object : DurableFiles() {
                override fun move(source: File, target: File) {
                    val now = ++moves == fatal
                    if (now && !after) throw Killed()
                    super.move(source, target)
                    if (now) throw Killed()
                }
            })
            assertThrows(Killed::class.java) { runBlocking { dying.takeWalk(started, walk()) } }
            val next = store()
            assertEquals(if (fatal == 2 && after) listOf("Morning loop") else emptyList(), next.walks.value.map { it.title })
            assertTrue(next.takeWalk(started, walk()))
            assertEquals(1, next.walks.value.size)
            assertArrayEquals(whole, File(recordings, "$id.btrack").readBytes())
        }
    }
    private class Killed : Error()

    @Test fun aFullDiskKeepsNothingAndSaysNothing() = runBlocking {
        val before = store()
        val full = store(object : DurableFiles() { override fun move(source: File, target: File) = throw IOException("No space left on device") })
        assertFalse(full.takeWalk(started, walk()))
        assertFalse(full.takeRoute(route))
        full.count()
        assertEquals(listOf(emptyList<Any>(), emptyList<Any>(), null, null), listOf(full.walks.value, full.state.value.routes, full.number, full.problem.value))
        assertEquals(emptySet<String>(), files().filterNot { it.endsWith("~tmp") }.toSet())
        assertTrue(before.takeWalk(started, walk()) && before.takeRoute(route))
    }

    @Test fun aWalkOfThePhonesOwnFromTheSameSecondStays() = runBlocking {
        journal("w1", started)
        val own = File(recordings, "w1.btrack").readBytes()
        val store = store()
        assertTrue(store.takeWalk(started, walk()))
        assertEquals(setOf("w1", id), store.walks.value.map { it.id }.toSet())
        assertArrayEquals(own, File(recordings, "w1.btrack").readBytes())
    }

    @Test fun oneThatIsBeingRecordedIsNotTouched() = runBlocking {
        journal("w1", started + 5)
        File(recordings, "current").writeText("w1.btrack")
        val before = listOf("w1.btrack", "current").map { File(recordings, it).readText() }
        val store = store(active = "w1")
        assertTrue(store.takeWalk(started, walk()))
        assertEquals(listOf(id), store.walks.value.map { it.id })
        assertEquals(before, listOf("w1.btrack", "current").map { File(recordings, it).readText() })
    }

    @Test fun whatIsHereAlreadyIsNotTakenTwiceNorChanged() = runBlocking {
        val store = store()
        assertTrue(store.takeWalk(started, walk()) && store.takeRoute(route))
        store.renameWalk(id, "My walk").join()
        store.saveRoute(route.copy(name = "My route", updatedMillis = 6), 5)
        for (one in listOf(store, store())) {
            assertTrue(one.has(id) && one.has(route.id))
            assertTrue(one.takeWalk(started, walk(name = "Other")) && one.takeRoute(route))
            assertEquals(listOf("My walk", "My route"), listOf(one.walks.value.single().title, one.state.value.routes.single().name))
        }
    }

    @Test fun whatTheUserDeletedStaysDeleted() = runBlocking {
        val store = store()
        assertTrue(store.takeWalk(started, walk()) && store.takeRoute(route))
        store.deleteWalk(id).join()
        assertEquals(RouteSave.SAVED, store.saveRoute(SavedRoute("own", "Own", emptyList(), emptyList(), 1, 1), null))
        store.update { it.copy(routes = emptyList()) }.join()
        for (one in listOf(store, store())) {
            assertTrue(one.has(id) && one.has(route.id))
            assertFalse(one.has("own"))
            assertTrue(one.takeWalk(started, walk()) && one.takeRoute(route))
            assertEquals(emptyList<Any>(), one.walks.value + one.state.value.routes)
        }
        assertEquals(emptySet<String>(), files())
    }

    @Test fun aLibraryHasOneNumberForAsLongAsItLives() = runBlocking {
        val first = store()
        assertNull(first.number)
        first.count()
        val number = first.number!!
        assertTrue(number != 0)
        first.count()
        assertEquals(listOf(number, number), listOf(first.number, store().number))
        library.deleteRecursively()
        val other = store().also { it.count() }
        assertNotEquals(number, other.number)
    }

    @Test fun notesThatCannotBeReadAreNeitherReplacedNorTakenForNone() = runBlocking {
        val store = store()
        store.takeWalk(started, walk())
        store.deleteWalk(id).join()
        val notes = File(library, "watch.txt").apply { writeText("garbled\n$id") }
        val next = store()
        next.count()
        assertNull(next.number)
        assertEquals("garbled\n$id", notes.readText())
    }
}
