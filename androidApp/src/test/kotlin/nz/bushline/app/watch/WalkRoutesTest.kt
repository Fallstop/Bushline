package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.elevation.DemFixture
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.LiveAlerts
import nz.bushline.shared.doc.GuideAlert
import nz.bushline.shared.doc.GuideAlerts
import nz.bushline.shared.elevation.DemAlignment
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.elevation.DemProfileResult
import nz.bushline.shared.elevation.DemProfiles
import nz.bushline.shared.elevation.DemSampler
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SectionMark
import nz.bushline.shared.tracking.SectionPoint
import nz.bushline.shared.tracking.TrackVertex
import nz.bushline.shared.tracking.TravelDirection
import nz.bushline.shared.watch.WatchRoute
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WalkRoutesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 0L

    /** East along the middle of a cell that has heights, a point every 50 m. */
    private val west = Nztm.forward(LatLon(-43.7, 169.95))
    private fun at(metres: Double, away: Double = 0.0) = Nztm.inverse(NztmPoint(west.easting + metres, west.northing + away))
    private val way = (0..100).map { at(it * 50.0) }
    private val long = Polyline.length(way)
    private fun section(start: Double = 0.0, end: Double = long, direction: TravelDirection = TravelDirection.FORWARD, points: List<LatLon> = way,
                        marks: List<SectionMark> = emptyList(), names: List<SectionPoint> = emptyList()) =
        SectionDefinition("doc:T1", "r1", "part-1", points.map { TrackVertex(it.lat, it.lon) }, start, end, direction, marks, names)

    private fun hut(id: String, name: String, at: LatLon, status: String = "OPEN") = DocHut(id, id, name, at, "huts", mapOf("USER_STATUS" to listOf(status)))
    private val doc = File("none").let { none ->
        DocSnapshot(emptyList(), listOf(hut("doc:A", "Āwhina Hut", at(1000.0, 30.0)), hut("doc:B", "Old Hut", at(3000.0, -120.0), "CLSD"), hut("doc:C", "Far Hut", at(2000.0, 900.0))),
            listOf(hut("doc:D", "End Campsite", at(5100.0))), none, none, none, "r1", null, "DOC")
    }
    private val guide = DocGuide(emptyMap(), emptyList(), mapOf("doc:A" to GuideAlerts(null, listOf(GuideAlert(null, "Bridge out", emptyList()))),
        "doc:B" to GuideAlerts(null, emptyList())), "g1", null, "DOC")

    /** A name on the watch's map, eight metres to the pixel. */
    private fun label(at: LatLon, kind: Int, id: Long, name: String): Pair<TileKey, ByteArray> {
        val (e, n) = Nztm.forward(at)
        val x = (e / 8).toInt()
        val y = ((8_192_000 - n) / 8).toInt()
        val text = name.toByteArray()
        return TileKey(1, x shr 7, y shr 7) to WatchLink.bytes(10 + text.size).put((x and 127).toByte()).put((y and 127).toByte()).put((kind or 0x30).toByte())
            .putShort(812).putInt(id.toInt()).put(text.size.toByte()).put(text).array()
    }
    private val labels = listOf(label(at(4000.0, 60.0), 10, 4_000_000_000, "Windy Shelter"), label(at(1000.0, 30.0), 0, WatchStays.id("doc:A"), "Awhina"),
        label(at(2500.0), 2, 77, "A Peak")).groupBy({ it.first }, { it.second }).mapValues { (_, bytes) -> bytes.reduce(ByteArray::plus) }

    private fun routes(doc: DocSnapshot? = this.doc, guide: DocGuide? = this.guide, names: (TileKey) -> ByteArray? = { labels[it] ?: ByteArray(0) },
                       profile: suspend (List<LatLon>, SectionDefinition?) -> DemProfile? = { _, _ -> null }) =
        WalkRoutes(scope, WatchStays({ doc }, { guide }, names), profile) { now }

    private fun WalkRoutes.route(section: SectionDefinition, title: String = "Ridge Track") =
        runBlocking { planned(WalkRoutes.id(section, title), section, title) }?.let(::Blob)

    private fun flat(line: List<LatLon>): DemProfile {
        val index = DemFixture.index()
        val built = DemProfiles.build(listOf(line), DemSampler(index, DemFixture.tiles(index)), DemAlignment(SourceKind.GNSS, "r1", "c".repeat(64)), PolicyDate(2026, 12, 28))
        return (built as DemProfileResult.Ready).profile
    }

    @Test fun aSectionIsSentInTheDirectionItIsFollowed() {
        val there = routes().route(section(marks = listOf(SectionMark(500.0, 1500.0, straight = true, closed = true))))!!
        assertEquals(Math.round(long), there.metres)
        assertEquals(way.first().let(Nztm::forward).easting, there.points.first().easting, 2.0)
        // 0x40 has an alert, 0x80 closed, 0x20 off the line; the last is where it ends.
        assertEquals(listOf("1000 64 Āwhina Hut", "3000 160 Old Hut", "4000 10 Windy Shelter", "5000 1 End Campsite"), there.passes)
        assertEquals(listOf(4_000_000_000), there.stops.filter { it.kind == 10 }.map { it.id })
        assertEquals(listOf(WatchRoute.Mark(500.0, 1500.0, 1), WatchRoute.Mark(500.0, 1500.0, 2)), there.marks)
        assertEquals(75, there.minutes)
        assertEquals(0, there.heights.size)

        val back = routes().route(section(1000.0, 4500.0, TravelDirection.REVERSE, marks = listOf(SectionMark(500.0, 1500.0, straight = false, closed = true))))!!
        assertEquals(3500, back.metres)
        assertEquals(at(4500.0).let(Nztm::forward).easting, back.points.first().easting, 20.0)
        assertEquals(listOf("500 10 Windy Shelter", "1500 160 Old Hut", "3500 64 Āwhina Hut"), back.passes)
        assertEquals(listOf(WatchRoute.Mark(3000.0, 3500.0, 1)), back.marks)
    }

    @Test fun whatItsMakerNamedIsAStopOnThePassItWasNamedOn() {
        val twice = way + way.asReversed().drop(1).take(60)
        val metres = Polyline.cumulative(twice)
        val names = listOf(SectionPoint(10, metres[10], "Ford"), SectionPoint(140, metres[140], "Lunch → here"), SectionPoint(160, metres[160], "Car park"))
        val route = routes(doc = null, names = { null }).route(section(end = metres.last(), points = twice, names = names))!!
        assertEquals(listOf("500 14 Ford", "7000 14 Lunch - here", "8000 15 Car park"), route.passes)
        val reversed = routes(doc = null, names = { null }).route(section(end = metres.last(), points = twice, names = names, direction = TravelDirection.REVERSE))!!
        assertEquals(listOf("0 14 Car park", "1000 14 Lunch - here", "7500 14 Ford", "8000 15 Finish"), reversed.passes)
    }

    @Test fun withHeightsItHasThePhonesOwnClimbAndIsMadeOnce() {
        var read = 0
        val routes = routes { line, _ -> read++; flat(line) }
        val route = routes.route(section())!!
        assertEquals(List(128) { 500 }, route.heights)
        now += 3_600_000
        routes.route(section())
        assertEquals(1, read)
        routes.route(section(direction = TravelDirection.REVERSE))
        assertEquals(2, read)
    }

    @Test fun heightsThatAreSlowAreNotWaitedForAndAreThereTheNextTime() = runBlocking {
        var slow = true
        val routes = routes { line, _ -> if (slow) delay(60_000); flat(line) }
        val began = System.nanoTime()
        assertEquals(0, routes.route(section())!!.heights.size)
        assertTrue((System.nanoTime() - began) / 1e9 < 4)
        slow = false
        assertEquals("not tried again at once", 0, routes.route(section())!!.heights.size)
        now += 10_000
        assertEquals(128, routes.route(section())!!.heights.size)
    }

    @Test fun aFaultInAnExtraOfTheWatchDoesNotEndTheApp() {
        val uncaught = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val walked = listOf(way.mapIndexed { i, p -> RecordedPoint(p, i * 40_000L, 5.0) })
            for ((broken, left) in listOf(routes { _, _ -> error("heights") } to true, routes(names = { error("names") }) to false)) {
                broken.prepare(1, section(), "Ridge Track")
                Thread.sleep(200)
                assertEquals(emptyList<Throwable>(), uncaught)
                assertEquals("without heights", left, broken.route(section()) != null)
                assertEquals("without heights", left, runBlocking { broken.back(walked) } != null)
            }
        } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
    }

    @Test fun aLineThatGoesNowhereIsNone() {
        assertNull(routes().route(section(1000.0, 1000.0)))
        assertNull(routes().route(section(points = listOf(way[0], way[0]), end = 0.0)))
    }

    /** The grid tells wrong lengths in Nepal, and at the equator south of Sri Lanka it has no end. */
    @Test(timeout = 20_000) fun farFromNewZealandThereIsNone() = runBlocking {
        for ((lat, lon) in listOf(28.0 to 86.7, -0.02 to 82.98)) {
            val line = (0..100).map { LatLon(lat + it * 4e-4, lon + it * 4e-4) }
            assertNull("$lat $lon", withTimeout(5_000) { runInterruptible(Dispatchers.Default) { routes().route(section(points = line, end = Polyline.length(line))) } })
            assertNull("$lat $lon", withTimeout(5_000) { runInterruptible(Dispatchers.Default) { runBlocking { routes().back(listOf(line.mapIndexed { i, p -> RecordedPoint(p, i * 40_000L, 5.0) })) } } })
        }
        val chathams = (0..100).map { LatLon(-43.9, -176.5 + it * 4e-4) }
        assertEquals(Polyline.length(chathams), routes().route(section(points = chathams, end = Polyline.length(chathams)))!!.metres.toDouble(), 1.0)
        assertNotNull(routes().back(listOf(chathams.mapIndexed { i, p -> RecordedPoint(p, i * 40_000L, 5.0) })))
    }

    @Test fun theIdIsAnotherForAnotherLineNameOrDirection() {
        val ids = listOf(section() to "Ridge", section() to "Ridge Track", section(direction = TravelDirection.REVERSE) to "Ridge", section(end = 4000.0) to "Ridge",
            section(start = 10.0) to "Ridge", section().copy(routeId = "doc:T2") to "Ridge", section().copy(revision = "r2") to "Ridge", section().copy(partId = "part-2") to "Ridge")
            .map { (section, title) -> WalkRoutes.id(section, title) }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids[0], WalkRoutes.id(section(), "Ridge"))
    }

    @Test fun theWayBackPassesTheSameHutsTheOtherWayRound() = runBlocking {
        val runs = listOf(way.subList(0, 71), way.subList(75, 101)).mapIndexed { r, run -> run.mapIndexed { i, p -> RecordedPoint(p, r * 9_000_000L + i * 40_000, 5.0) } }
        val back = Blob(routes { line, section -> assertNull(section); flat(line) }.back(runs)!!)
        assertEquals("Way back", back.name)
        assertEquals(5000.0, back.metres.toDouble(), 5.0)
        assertEquals(listOf("0 1 End Campsite", "1000 10 Windy Shelter", "2000 160 Old Hut", "4000 64 Āwhina Hut", "5000 15 Finish"), back.passes)
        assertEquals(1, back.marks.single().kind.minus(1))
        assertEquals(List(128) { 500 }, back.heights)
        // 50 m in 40 s, or 4.5 km an hour.
        assertEquals(5000 / 4500.0 * 60, back.minutes.toDouble(), 2.0)
        assertNull(routes().back(emptyList()))
        assertNull(routes().back(listOf(runs[0].take(1))))
    }

    @Test fun whatIsMissingOfThePlacesIsLookedForAgainLater() {
        var names: ByteArray? = null
        val routes = routes(names = { names ?: return@routes null; labels[it] ?: ByteArray(0) }) { line, _ -> flat(line) }
        assertEquals(3, routes.route(section())!!.stops.size)
        names = ByteArray(0)
        now += 10_000
        assertEquals(4, routes.route(section())!!.stops.size)
    }
}
