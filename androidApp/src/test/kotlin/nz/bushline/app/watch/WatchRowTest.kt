package nz.bushline.app.watch

import nz.bushline.app.library.WristThings
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.watch.WatchReader
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId

class WatchRowTest {
    private val zone = ZoneId.of("Pacific/Auckland")
    /** Saturday 27 December 2025 at 08:00 there. */
    private val morning = 1_766_775_600_000

    private fun walk(title: String, began: Long = morning, minutes: Int = 90, at: LatLon = LatLon(-41.0, 173.0)) =
        RecordingSummary("w$began", title, began, began + minutes * 60_000, listOf(listOf(RecordedPoint(at, began, null), RecordedPoint(LatLon(at.lat + 0.01, at.lon), began + 1000, null))), true)
    private fun WatchRow.words() = "$name|$note"

    @Test fun aPlaceIsWrittenAsTheWatchReadsIt() {
        val row = WatchRow(0x89abcdef.toInt(), 12, Nztm.inverse(NztmPoint(1_600_000.4, 5_400_000.2)), "Ridge", "4.20 km, 1 h")
        with(WatchReader(row.bytes())) {
            assertEquals(listOf<Any>(0x89abcdefL, 12, 64 or 8, 1_600_000, 5_400_000, -32768, "Ridge", "4.20 km, 1 h", 0), listOf(u32(), u8(), u8(), i32(), i32(), i16(), str8(), str8(), left))
        }
        // As the script cuts a name: without what is in brackets, then without the last words.
        val long = WatchRow(1, 12, null, "Āwhina Hut to the Upper Valley and Back (unmarked track)", "")
        assertEquals("Āwhina Hut to the Upper Valley and Back", with(WatchReader(long.bytes())) { repeat(16) { u8() }; str8() })
    }

    @Test fun aWalkThatTheScriptNamedReadsAsInItsOwnList() {
        assertEquals("Upper Valley Hut|Sat 27 Dec, 1.11 km, 1 h 30 min", WatchRow.of(walk("Upper Valley Hut, Sat 27 Dec"), emptyList(), zone).words())
        assertEquals("Upper Valley Hut|Sat 27 Dec, 08:00, 1.11 km", WatchRow.of(walk("Upper Valley Hut, Sat 27 Dec, 08:00"), emptyList(), zone).words())
        // Words of the user's own after a comma are no day.
        assertEquals("Lunch, then 3 May|Sat 27 Dec, 1.11 km, 45 min", WatchRow.of(walk("Lunch, then 3 May", minutes = 45), emptyList(), zone).words())
    }

    @Test fun walksOfThePhoneHaveTheirDayAndTheTimeWhereThatIsNotEnough() {
        val first = walk("Walk")
        val second = walk("Walk", morning + 4 * 3_600_000)
        val other = walk("Walk", morning + 24 * 3_600_000)
        val named = walk("Ridge", morning + 5 * 3_600_000)
        val all = listOf(named, other, second, first)
        assertEquals(listOf("Ridge|Sat 27 Dec, 1.11 km, 1 h 30 min", "Walk|Sun 28 Dec, 1.11 km, 1 h 30 min", "Walk|Sat 27 Dec, 12:00, 1.11 km", "Walk|Sat 27 Dec, 08:00, 1.11 km"),
            all.map { WatchRow.of(it, all, zone).words() })
        assertEquals("Walk", WatchRow.of(walk("路线"), emptyList(), zone).name)
    }

    @Test fun idsAreWhenAWalkBeganAndNeverNoneForARoute() {
        assertEquals(1_766_775_600, WatchRow.id(walk("Walk", morning + 999)))
        fun route(id: String) = WatchRow.id(SavedRoute(id, "", emptyList(), emptyList(), 0, 0))
        // CRC-32's own test.
        assertEquals(0xcbf43926.toInt(), route("123456789"))
        assertEquals(1, route(""))
        // One that came from the watch has the script's id, so that it is not there twice while the script has it too.
        assertEquals(0x89abcdef.toInt(), route(WristThings.routeId(0x89abcdef.toInt())))
        assertEquals(5, route(WristThings.routeId(5)))
    }
}
