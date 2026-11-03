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

    @Test fun listsOneKindNewestFirst() {
        assertEquals(listOf("p-far", "p-near"), arrange(yourItems(live, abelTasman, listOf(YourKind.Places)), "", ListSort.Recent, abelTasman).map { it.id })
        assertEquals(listOf("r-far", "p-far", "r-near", "p-near", "w"), yourItems(live, abelTasman).map { it.id })
    }

    @Test fun nearbyPutsWhatIsAroundTheMapFirstAndCountsBeingInsideARouteAsHere() {
        val items = yourItems(live, abelTasman, listOf(YourKind.Routes))
        assertEquals(listOf("r-near", "r-far"), arrange(items, "", ListSort.Nearby, abelTasman).map { it.id })
        assertEquals(0.0, items.first { it.id == "r-near" }.distanceFrom(LatLon(-40.955, 173.05))!!, 0.001)
    }

    @Test fun aLoopIsAsFarAsItsLineNotItsBox() {
        val ring = listOf(LatLon(-41.0, 173.0), LatLon(-41.0, 173.2), LatLon(-41.2, 173.2), LatLon(-41.2, 173.0), LatLon(-41.0, 173.0))
        val loop = SavedRoute("loop", "Valley loop", ring.map(Pt::of), ring.zipWithNext().map { (a, b) -> Leg(LegMode.STRAIGHT, listOf(Pt.of(a), Pt.of(b))) }, 1, 1)
        val inside = routeItem(loop).distanceFrom(LatLon(-41.1, 173.1))!!
        assertEquals(8_400.0, inside, 300.0)
    }

    @Test fun searchMatchesNamesWithoutCase() {
        assertEquals(listOf("r-near"), arrange(yourItems(live, abelTasman), "coast", ListSort.Recent, abelTasman).map { it.id })
        assertEquals(emptyList<String>(), arrange(yourItems(live, abelTasman), "hut", ListSort.Recent, abelTasman).map { it.id })
    }

    @Test fun homeShowsNearbyThingsFirstThenTheMostRecent() {
        val quick = quickYours(yourItems(live, abelTasman), abelTasman, limit = 4)
        assertEquals(listOf("r-near", "p-near", "r-far", "p-far"), quick.map { it.id })
        assertEquals(listOf("r-far", "p-far"), quickYours(yourItems(live, null), null, limit = 2).map { it.id })
    }
}
