package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nz.bushline.app.elevation.DemFixture
import nz.bushline.app.library.LibraryStore
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.elevation.DemAlignment
import nz.bushline.shared.elevation.DemProfileResult
import nz.bushline.shared.elevation.DemProfiles
import nz.bushline.shared.elevation.DemSampler
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.watch.WatchRoute
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.sin

/** The rows and routes that a watch is given of a real Library. */
class PhoneLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val began = 1_766_900_000
    private val start = Nztm.forward(LatLon(-41.0, 173.0))
    private fun at(east: Double, north: Double = 0.0) = Nztm.inverse(NztmPoint(start.easting + east, start.northing + north))

    private fun line(count: Int, east: Double = 0.0, step: Double = 20.0) = List(count) { Pt.of(at(east + it * step, 40 * sin(it / 9.0))) }
    private fun route(id: String, updated: Long, vararg legs: Leg, name: String = "Route $id") =
        SavedRoute(id, name, listOf(legs.first().points.first()) + legs.map { it.points.last() }, legs.toList(), 1, updated)
    private fun leg(line: List<Pt>) = Leg(LegMode.IMPORTED, line)

    private fun walk(id: String, from: Int, count: Int, title: String = id, end: Boolean = true, east: Int = 5, pause: Int = -1) {
        SessionJournal(File(recordings, "$id.btrack"), JournalBatch(10_000, 1 shl 20)).use { journal ->
            fun time(s: Int) = ClockReading("boot", s * 1_000_000_000L, (from + s) * 1000L + 750)
            fun add(kind: RecordKind, s: Int, fix: PositionFix? = null) = journal.append(SessionRecord(journal.nextSequence, kind, time(s), id, fix = fix), durable = false)
            add(RecordKind.START, 0)
            repeat(count) { i ->
                if (i == pause) { add(RecordKind.PAUSE, i); add(RecordKind.RESUME, i) }
                add(RecordKind.FIX, i + 1, at(i * east + if (pause in 1..i) 300.0 else 0.0).let { PositionFix(it.lat, it.lon, time(i + 1), "gps", false, 5.0) })
            }
            if (end) add(RecordKind.STOP, count + 1)
        }
        File(recordings, "$id.title").writeText(title)
    }

    private val library by lazy { temp.newFolder("library") }
    private val recordings by lazy { temp.newFolder("recordings") }
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun store(active: String? = null) = LibraryStore(library, recordings, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) { active }.also { runBlocking { it.start().join() } }
    private fun LibraryStore.keep(vararg routes: SavedRoute) = apply { runBlocking { for (route in routes) saveRoute(route, null) } }
    private fun phone(store: LibraryStore = store()) = PhoneLibrary(store, WalkRoutes(worker, WatchStays({ null }, { null }, { null }), { _, _ -> null }, { 0 }))
    /** With an elevation service that reads one line at a time, as the app's does. */
    private fun withHeights(store: LibraryStore, ms: Long): PhoneLibrary {
        val one = Mutex()
        val index = DemFixture.index()
        return PhoneLibrary(store, WalkRoutes(worker, WatchStays({ null }, { null }, { null }), { line, _ ->
            one.withLock { delay(ms) }
            (DemProfiles.build(listOf(line), DemSampler(index, DemFixture.tiles(index)), DemAlignment(SourceKind.GNSS, "r1", "c".repeat(64)), PolicyDate(2026, 12, 28)) as DemProfileResult.Ready).profile
        }) { 0 })
    }
    private fun PhoneLibrary.names() = runBlocking { rows() }.map { it.name }
    private fun PhoneLibrary.blob(from: Int, id: Int) = (runBlocking { route(from, id) } as WalkRoute.Found).blob
    private fun PhoneLibrary.why(from: Int, id: Int) = (runBlocking { route(from, id) } as WalkRoute.None).why

    @Test fun routesAndWalksAreListedTogetherTheNewestFirst() {
        walk("morning", began, 100)
        walk("under way", began + 9000, 100, end = false)
        walk("interrupted", began + 9500, 100, end = false)
        walk("nowhere", began + 9600, 0)
        val store = store("under way").keep(route("old", began * 1000L - 1, leg(line(100))), route("new", began * 1000L + 5000, leg(line(100))))
        val phone = phone(store)
        assertTrue(phone.ready.value)
        assertEquals(listOf("Route new", "morning", "Route old"), phone.names())
        runBlocking { store.saveRoute(route("old", began * 1000L + 6000, leg(line(60)), name = "Changed"), began * 1000L - 1); store.deleteWalk("morning").join() }
        assertEquals(listOf("Changed", "Route new"), phone.names())
        assertEquals("1.19 km, 20 min", runBlocking { phone.rows() }.first().note)
    }

    @Test fun aRowSaysTheSameTimeAsTheRouteItself() {
        val phone = phone(store().keep(route("a", 9, leg(line(300)))))
        val row = runBlocking { phone.rows() }.single()
        val route = WatchRoute.decode(phone.blob(RouteTopic.SAVED, row.id))
        assertEquals(row.note, listOf(WatchWords.distance(route.metres), WatchWords.walk(route.minutes)).joinToString())
        assertEquals("Route a", route.name)
    }

    @Test fun itIsSoAlsoForOneWithAGapAsLongAsTheRest() {
        val far = line(100).last().latLon
        val phone = phone(store().keep(route("two", 9, leg(line(100)), Leg(LegMode.STRAIGHT, listOf(Pt.of(far), Pt.of(at(6000.0)))), leg(line(100, east = 6000.0)))))
        val row = runBlocking { phone.rows() }.single()
        val route = WatchRoute.decode(phone.blob(RouteTopic.SAVED, row.id))
        assertEquals(row.note, listOf(WatchWords.distance(route.metres), WatchWords.walk(route.minutes)).joinToString())
    }

    @Test fun theHeightsOfManyRoutesAreReadInTurnAndNoneGoesWithout() {
        val west = Nztm.forward(LatLon(-43.7, 169.95))
        val lines = List(30) { k -> leg(List(60) { Pt.of(Nztm.inverse(NztmPoint(west.easting + it * 50, west.northing + k))) }) }
        val phone = withHeights(store().keep(*Array(30) { route("$it", 1000L - it, lines[it]) }), ms = 100)
        // Those that it did not get to are there the next time.
        val asked = (1..5).map { runBlocking { phone.rows() } }.takeWhile { rows -> rows.any { ", " !in it.note } }.size
        val without = runBlocking { phone.rows() }.filter { WatchRoute.decode(phone.blob(RouteTopic.SAVED, it.id)).heights.isEmpty() }
        assertEquals(emptyList<String>(), without.map { it.name })
        assertTrue("$asked", asked < 5)
    }

    @Test fun anArchivedRouteOf100000PointsIsNotOpenedForTheListAndIsForItself() {
        val big = route("big", 9, leg(line(100_000, step = 1.5)))
        store().keep(big)
        val store = store()
        assertNotNull(store.state.value.routes.single().archive)
        val phone = phone(store)
        val archive = library.walkTopDown().filter { it.isFile && it.length() > 100_000 }.toList()
        assertTrue(archive.isNotEmpty())
        val away = archive.map { it to it.readBytes() }
        archive.forEach { it.delete() }
        val row = runBlocking { phone.rows() }.single()
        assertEquals(WatchWords.distance(big.length), row.note)
        assertEquals(row.bytes().size, WatchRow.of(big, null).bytes().size)
        // Damaged, it is no route, and that is no fault of the app's.
        assertEquals(WatchMessage.NO_WAY, phone.why(RouteTopic.SAVED, row.id))
        away.forEach { (file, bytes) -> file.writeBytes(bytes) }
        val blob = phone(store).blob(RouteTopic.SAVED, row.id)
        val route = WatchRoute.decode(blob)
        assertTrue(blob.size <= 4096)
        assertEquals(big.length, route.metres, 1.0)
        assertEquals(start.easting, route.points[0], 8.0)
        assertEquals(start.easting + 149_998.5, route.points[route.points.size - 2], 8.0)
    }

    @Test fun theGapBetweenTwoPartsIsMarked() {
        val phone = phone(store().keep(route("two", 9, leg(line(100)), Leg(LegMode.STRAIGHT, listOf(line(100).last(), Pt.of(at(2500.0)))), leg(line(100, east = 2500.0)))))
        val route = WatchRoute.decode(phone.blob(RouteTopic.SAVED, runBlocking { phone.rows() }.single().id))
        val gap = route.marks.single { it.kind == WatchRoute.NO_TRACK }
        // In the measure of the whole, which leaves the gap out as the Library does.
        assertTrue("$gap of ${route.metres}", gap.to - gap.from in 450.0..530.0)
        assertEquals(start.easting + 2500 + 99 * 20, route.points[route.points.size - 2], 8.0)
    }

    @Test fun shortForeignAndDeletedOnes() {
        val abroad = List(50) { Pt(47.0, 11.0 + it * 0.001) }
        val store = store().keep(route("short", 9, leg(listOf(Pt.of(at(0.0)), Pt.of(at(400.0))))), route("abroad", 8, leg(abroad)),
            route("still", 7, leg(listOf(Pt.of(at(0.0)), Pt.of(at(0.0))))))
        val phone = phone(store)
        val rows = runBlocking { phone.rows() }.associateBy { it.name }
        assertEquals(400.0, WatchRoute.decode(phone.blob(RouteTopic.SAVED, rows.getValue("Route short").id)).metres, 1.0)
        assertEquals(WatchMessage.NO_WAY, phone.why(RouteTopic.SAVED, rows.getValue("Route abroad").id))
        assertEquals(WatchMessage.NO_WAY, phone.why(RouteTopic.SAVED, rows.getValue("Route still").id))
        // Its row has no place, for the grid is wrong there.
        assertArrayEquals(ByteArray(8), rows.getValue("Route abroad").bytes().copyOfRange(6, 14))
        assertEquals(WatchMessage.GONE, phone.why(RouteTopic.SAVED, 12345))
        assertEquals(WatchMessage.GONE, phone.why(RouteTopic.WALKED, rows.getValue("Route short").id))
    }

    @Test fun aWalkIsSettledAndInTheDirectionItWasWalked() {
        walk("w", began, 1200, title = "Ridge and back", pause = 600)
        walk("one", began + 5000, 1)
        val store = store()
        assertNotNull(store.walks.value.first { it.id == "w" }.index)
        val phone = phone(store)
        val route = WatchRoute.decode(phone.blob(RouteTopic.WALKED, began))
        assertEquals("Ridge and back", route.name)
        assertEquals(start.easting, route.points[0], 8.0)
        assertEquals(start.easting + 1199 * 5 + 300, route.points[route.points.size - 2], 8.0)
        assertEquals(1, route.marks.count { it.kind == WatchRoute.NO_TRACK })
        assertEquals(WatchMessage.NO_WAY, phone.why(RouteTopic.WALKED, began + 5000))
        runBlocking { store.deleteWalk("w").join() }
        assertEquals(WatchMessage.GONE, phone.why(RouteTopic.WALKED, began))
    }

    /** pebble/test/library_test.c has the watch read the same bytes. */
    @Test fun aListAndARouteAreTheBytesThatTheWatchReads() {
        walk("watch-$began", began, 200, title = "Āwhina Hut, Sun 28 Dec", pause = 100)
        val gap = Leg(LegMode.STRAIGHT, listOf(line(40).last(), Pt.of(at(1000.0))))
        val phone = phone(store().keep(route("kepler", began * 1000L + 5000, leg(line(40)), gap, leg(line(30, east = 1000.0)), name = "Kepler 1").copy(pointNames = mapOf(1 to "Ford"))))
        val rows = runBlocking { phone.rows() }
        assertEquals(golden(0xc4), "02" + rows.joinToString("") { it.bytes().toHexString() })
        assertEquals(golden(0xc6), "01" + WatchLink.bytes(4).putInt(rows[0].id).array().toHexString() + phone.blob(RouteTopic.SAVED, rows[0].id).toHexString())
    }

    @Test fun aLibraryThatCannotBeReadIsNeverReady() {
        library.mkdirs()
        File(library, "library.json").writeText("incomplete")
        assertFalse(phone().ready.value)
    }
}
