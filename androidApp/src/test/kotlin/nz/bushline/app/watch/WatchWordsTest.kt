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
}
