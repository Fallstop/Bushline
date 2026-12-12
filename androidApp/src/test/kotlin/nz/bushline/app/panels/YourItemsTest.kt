package nz.bushline.app.panels

import nz.bushline.app.shell.ListSort
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.YourKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YourItemsTest {
    private val abelTasman = LatLon(-40.95, 173.05)
    private val wellington = LatLon(-41.29, 174.78)

    private fun place(id: String, name: String, at: LatLon, t: Long) = SavedPlace(id, name, Pt.of(at), createdMillis = t)
    private fun route(id: String, name: String, from: LatLon, t: Long) = SavedRoute(id, name, listOf(Pt.of(from)),
        listOf(Leg(LegMode.STRAIGHT, listOf(Pt.of(from), Pt(from.lat + 0.01, from.lon)))), t, t)

    private val live = LiveUi(
        yours = LibraryFile(
            places = listOf(place("p-near", "Swim stop", LatLon(-40.951, 173.051), 100), place("p-far", "Car park", wellington, 300)),
            routes = listOf(route("r-near", "Coast track", LatLon(-40.96, 173.05), 200), route("r-far", "Ridge", LatLon(-41.3, 174.8), 400)),
        ),
        walks = listOf(RecordingSummary("w", "Morning walk", 50, 60, listOf(listOf(RecordedPoint(wellington, 50, 5.0))), true)),
    )

    @Test fun savedSearchKeepsAnOldExactMatchAheadOfNewNotesAndSortsByDistance() {
        val base = yourItems(live).first { it.id == "p-far" }
        val notes = List(100) { base.copy(id = "n$it", note = "kōwhai by the bridge") }
        val rows = notes + listOf(base.copy(id = "fragment", title = "Tiny Kōwhai"),
            base.copy(id = "prefix", title = "Kōwhai hut"), base.copy(id = "far", title = "Kowhai"),
            base.copy(id = "near", title = "Kōwhai", point = abelTasman))
        assertEquals(listOf("near", "far", "prefix", "fragment", "n0"),
            matchingItems(rows, "Kowhai", abelTasman).map { it.id })
        assertEquals(emptyList<String>(), matchingItems(rows, "!!!", abelTasman).map { it.id })
        assertEquals(listOf("near"), matchingItems(rows, "", abelTasman, limit = 1).map { it.id })
    }

    @Test fun listsOneKindNewestFirst() {
        val places = yourItems(live, listOf(YourKind.Places))
        assertEquals(listOf("p-far", "p-near"), arrange(places, "", ListSort.Recent, distances(places, abelTasman)).map { it.id })
        assertEquals(listOf("r-far", "p-far", "r-near", "p-near", "w"), yourItems(live).map { it.id })
    }

    @Test fun nearbyPutsWhatIsAroundTheMapFirstAndCountsBeingInsideARouteAsHere() {
        val items = yourItems(live, listOf(YourKind.Routes))
        assertEquals(listOf("r-near", "r-far"), arrange(items, "", ListSort.Nearby, distances(items, abelTasman)).map { it.id })
        assertEquals(0.0, items.first { it.id == "r-near" }.distanceFrom(LatLon(-40.955, 173.05))!!, 0.001)
    }

    @Test fun aLoopIsAsFarAsItsLineNotItsBox() {
        val ring = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.2), LatLon(-41.2, 173.2), LatLon(-41.2, 173.0), LatLon(-41.0, 173.0))
        val loop = SavedRoute("loop", "Valley loop", ring.map(Pt::of), ring.zipWithNext().map { (a, b) -> Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b))) }, 1, 1)
        val inside = routeItem(loop).distanceFrom(LatLon(-41.1, 173.1))!!
        assertEquals(8_400.0, inside, 300.0)
        // Far beyond the exact range only the box is measured, which is never more than the line.
        val far = LatLon(-43.0, 173.1)
        assertTrue(distances(listOf(routeItem(loop)), far, exactWithin = 1_000.0).values.single() <= routeItem(loop).distanceFrom(far)!!)
    }

    @Test fun aLongRouteFarAwayIsStillMeasuredToItsLine() {
        val diagonal = listOf(LatLon(-41.0, 173.0), LatLon(-42.0, 174.0))
        val long = routeItem(SavedRoute("d", "Long", diagonal.map(Pt::of), listOf(Leg(LegMode.STRAIGHT, diagonal.map(Pt::of))), 1, 1))
        val east = LatLon(-41.0, 174.36)
        assertEquals(long.distanceFrom(east)!!, distances(listOf(long), east).values.single(), 1.0)
        assertTrue(distances(listOf(long), east).values.single() > 60_000)
    }

    @Test fun anImportedRoutesGapIsNotPartOfIt() {
        val a = listOf(Pt(-41.0, 173.0), Pt(-41.0, 173.05))
        val b = listOf(Pt(-41.0, 173.3), Pt(-41.0, 173.35))
        val legs = listOf(Leg(LegMode.IMPORTED, a), Leg(LegMode.STRAIGHT, listOf(a.last(), b.first())), Leg(LegMode.IMPORTED, b))
        val item = routeItem(SavedRoute("g", "Two parts", a + b, legs, 1, 1))
        assertEquals(2, item.lines.size)
        assertTrue(item.distanceFrom(LatLon(-41.0, 173.175))!! > 9_000)
    }

    @Test fun searchMatchesNamesWithoutCase() {
        assertEquals(listOf("r-near"), arrange(yourItems(live), "coast", ListSort.Recent, emptyMap()).map { it.id })
        assertEquals(emptyList<String>(), arrange(yourItems(live), "hut", ListSort.Recent, emptyMap()).map { it.id })
    }

    @Test fun homeShowsNearbyThingsFirstThenTheMostRecent() {
        val all = yourItems(live)
        val quick = quickYours(all, distances(all, abelTasman), limit = 4)
        assertEquals(listOf("r-near", "p-near", "r-far", "p-far"), quick.map { it.id })
        assertEquals(listOf("r-far", "p-far"), quickYours(all, distances(all, null), limit = 2).map { it.id })
        assertEquals("139 m SE", withBearings(all, abelTasman).first { it.id == "p-near" }.figure)
    }
}
