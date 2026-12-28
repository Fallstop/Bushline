package nz.bushline.app.watch

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same words as in pebble/test/gpx.test.ts, for the watch must read the same name of the same place from either. */
class WatchWordsTest {
    @Test fun wordsAreInLettersThatTheWatchHas() {
        assertEquals(listOf("Caslav - Grosser Weg", "trail", ""), listOf("Čáslav → Großer Weg", "东京 trail 🏔", "路线").map(WatchWords::plain))
        assertEquals("Ōtamatea \"A\" to B’s... 1½ h", WatchWords.plain("O\u0304tamatea  “A” to\nB‘s… 1½ h"))
    }

    @Test fun aRouteAlwaysHasAName() {
        assertEquals("Route", WatchWords.name("路线"))
        assertEquals("Welcome Flat Hut to Copland Pass", WatchWords.name("Welcome Flat Hut to Copland Pass and Hooker Valley (unmarked)"))
    }

    /** What words.ts says for the same figures. */
    @Test fun figuresAreAsTheScriptWordsThem() {
        assertEquals("0 m|999 m|1.00 km|1.00 km|1.01 km|9.99 km|9.99 km|10.0 km|10.1 km|12.3 km|99.9 km|100 km|150 km",
            listOf(0.0, 999.4, 999.5, 1005.0, 1015.0, 9994.0, 9995.0, 10_049.0, 10_050.0, 12_350.0, 99_949.0, 99_950.0, 150_400.0).joinToString("|", transform = WatchWords::distance))
        assertEquals("5 min|5 min|10 min|25 min|30 min|1 h|45 min|1 h|1½ h|7½ h|9¾ h|10 h|24 h",
            listOf(0.0, 4.0, 7.5, 27.4, 27.5, 52.5, 52.4, 67.4, 82.5, 450.0, 592.4, 592.5, 1440.0).joinToString("|", transform = WatchWords::walk))
        assertEquals("0 s|59 s|1 min|59 min|1 h 0 min|12 h 34 min", listOf(0L, 59L, 60L, 3599L, 3600L, 45_296L).joinToString("|", transform = WatchWords::elapsed))
    }
}
