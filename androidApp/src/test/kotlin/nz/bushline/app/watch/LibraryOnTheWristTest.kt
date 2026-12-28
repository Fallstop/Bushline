package nz.bushline.app.watch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.shared.doc.GuideRef
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.SavedRoute
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** LIST, ROUTE and SHOW of the phone's Library over the link: what is said, when, and in which order. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryOnTheWristTest {
    /** Bits 10 and 29, and with the Library also 18, 25 and 28. */
    private val without = "00040020"
    private val with = "00040432"

    private inner class Phone(private val test: TestScope, read: Boolean = true, show: WatchShow = WatchShow(test.backgroundScope) { false }) {
        val library = FakeLibrary(read)
        val sent = mutableListOf<String>()
        var take: suspend () -> Sent = { Sent.TAKEN }
        private val tiles = object : WatchTiles {
            override val holding = MutableStateFlow(Holding(0, 0))
            override fun tile(key: TileKey) = WatchTile.Drawn(ByteArray(3) { 9 })
        }
        val link = test.link(tiles, library = library, show = show) { type, body ->
            if (type == 0xca) return@link Sent.TAKEN
            sent += "%02x ".format(type) + body.toHexString()
            take()
        }
        fun ask(type: Int, body: String = "", room: Int = 1900) = link.heard(type, body.hexToByteArray(), room)
        fun all(): List<String> { test.runCurrent(); return sent.toList().also { sent.clear() } }
        fun opened() = apply { link.opened(); all() }
    }
    private fun ready(bits: String) = "c1 0100000000$bits"
    private fun row(id: Int, name: String = "Loop") = WatchRow(id, 13, LatLon(-41.0, 173.0), name, "4.2 km")

    @Test fun readyDoesNotWaitForTheLibraryAndSaysItWhenItIsThere() = runTest {
        val phone = Phone(this, read = false)
        phone.link.opened()
        assertEquals(listOf(ready(without)), phone.all())
        phone.library.ready.value = true
        assertEquals(listOf(ready(with)), phone.all())
        phone.ask(1, "01")
        assertEquals(listOf(ready(with)), phone.all())
    }

    @Test fun aListIsAnsweredWithAsManyRowsAsFitAndNeverOneCutShort() = runTest {
        val phone = Phone(this).opened()
        phone.ask(0x44, "02")
        assertEquals(listOf("c4 02"), phone.all())
        phone.library.rows = { List(40) { row(it + 1) } }
        val size = row(1).bytes().size
        phone.ask(0x44, "02")
        assertEquals(1 + 30 * size, phone.all().single().length / 2 - 1)
        phone.ask(0x44, "02", room = 1 + 7 * size + 5)
        assertEquals("c4 02" + (1..7).joinToString("") { row(it).bytes().toHexString() }, phone.all().single())
        // The Library as it is by then.
        phone.library.rows = { listOf(row(77)) }
        phone.ask(0x44, "02")
        assertEquals(listOf("c4 02" + row(77).bytes().toHexString()), phone.all())
        // For the script, and a list that this phone has not.
        phone.ask(0x04, "02"); phone.ask(0x44, "00"); phone.ask(0x44)
        assertEquals(emptyList<String>(), phone.all())
    }

    @Test fun aLibraryThatIsStillBeingReadIsWaitedForWithinSixSeconds() = runTest {
        val phone = Phone(this, read = false).opened()
        phone.library.rows = { listOf(row(1)) }
        phone.library.route = { _, _ -> WalkRoute.Found(byteArrayOf(5)) }
        phone.ask(0x44, "02"); phone.ask(0x46, "0407000000")
        advanceTimeBy(3_000)
        assertEquals(emptyList<String>(), phone.all())
        phone.library.ready.value = true
        assertEquals(listOf(ready(with), "c6 040700000005", "c4 02" + row(1).bytes().toHexString()), phone.all())

        val never = Phone(this, read = false).opened()
        never.ask(0x44, "02"); never.ask(0x46, "0407000000")
        advanceTimeBy(5_900)
        // The script's own list can be there, and a route is ready the next time.
        assertEquals(listOf("cf 0600", "cf 0405"), never.all())
    }

    @Test fun routesOfTheLibraryAreAnsweredAsTheOthers() = runTest {
        val phone = Phone(this).opened()
        phone.library.route = { from, id -> if (id == 7) WalkRoute.Found(byteArrayOf(from.toByte(), 9)) else WalkRoute.None(WatchMessage.GONE) }
        phone.ask(0x46, "0107000000"); assertEquals(listOf("c6 01070000000109"), phone.all())
        phone.ask(0x46, "0407000000"); assertEquals(listOf("c6 04070000000409"), phone.all())
        phone.ask(0x46, "0408000000"); assertEquals(listOf("cf 0605"), phone.all())
        phone.library.route = { _, _ -> awaitCancellation() }
        phone.ask(0x46, "0107000000")
        // Tiles do not wait for it.
        phone.ask(0x43, "0301000000")
        assertEquals(listOf("c3"), phone.all().map { it.take(2) })
        advanceTimeBy(5_900)
        assertEquals(listOf("cf 0600"), phone.all())
    }

    @Test fun aFaultCostsItsAnswerAndNothingElse() = runTest {
        val phone = Phone(this)
        phone.library.number = 5
        phone.opened()
        phone.library.rows = { error("A fault") }
        phone.library.route = { _, _ -> error("Another") }
        phone.library.has = { throw IOException("The disk is gone") }
        phone.ask(0x44, "02"); phone.ask(0x46, "0107000000"); phone.ask(0x4b, golden(0x8b))
        advanceTimeBy(60_000)
        assertEquals(listOf("cb 0005000000"), phone.all().distinct())
        phone.ask(0x43, "0301000000")
        assertEquals(listOf("c3"), phone.all().map { it.take(2) })
        phone.library.rows = { emptyList() }
        phone.ask(0x44, "02")
        assertEquals(listOf("c4 02"), phone.all())
    }

    private val wish = WatchShow.Wish.of(SavedRoute("r1", "Kepler 1", emptyList(), emptyList(), 0, 0))

    @Test fun whatIsShownIsSaidByItsIdAndName() {
        assertEquals("01" + WatchLink.bytes(4).putInt(WatchRow.id(SavedRoute("r1", "", emptyList(), emptyList(), 0, 0))).array().toHexString() + "084b65706c65722031", wish.bytes().toHexString())
        assertEquals(golden(0xcc).drop(10), wish.bytes().toHexString().drop(10))
        // A walk by the name that its row has.
        val walk = RecordingSummary("w", "Hooker Valley, Sat 27 Dec", 1_766_965_120_000, 1_766_975_120_000, emptyList(), true)
        assertEquals("0480bf51690d" + "Hooker Valley".toByteArray().toHexString(), WatchShow.Wish.of(walk).bytes().toHexString())
        val guide = WatchShow.Wish.of(GuideRef("doc:walk:7", null, "Āwhina Track", null, null, null, 0, 0)).bytes().toHexString()
        assertEquals("00" + WatchLink.bytes(4).putInt(WatchStays.id("doc:walk:7").toInt()).array().toHexString(), guide.take(10))
    }

    @Test fun anOpenWatchAppIsShownItAtOnceAndNotOpenedAnew() = runTest {
        var opened = 0
        val show = WatchShow(backgroundScope) { opened++; true }
        val phone = Phone(this, show = show).opened()
        phone.ask(1, "01")
        phone.all()
        val done = async { show.show(wish) }
        assertEquals(listOf("cc " + wish.bytes().toHexString()), phone.all())
        assertTrue(done.await())
        assertEquals(0, opened)
        // Once, also if its link is made anew.
        phone.link.closed(); phone.ask(1, "01")
        assertEquals(listOf(ready(with)), phone.all())
    }

    @Test fun aWatchAppThatIsOpenedFirstSpeaksThenHasReadyAndThenThis() = runTest {
        lateinit var phone: Phone
        val show = WatchShow(backgroundScope) { true }
        phone = Phone(this, show = show)
        val done = async { show.show(wish) }
        advanceTimeBy(2_000)
        phone.link.opened()
        advanceTimeBy(3_000)
        // It has opened, but has not spoken: there is nothing to draw on yet.
        assertEquals(listOf(ready(with)), phone.all())
        phone.ask(1, "01")
        phone.ask(0x43, "0301000000")
        assertEquals(listOf(ready(with), "cc " + wish.bytes().toHexString(), "c3 03010000000300090909"), phone.all())
        assertTrue(done.await())
        advanceTimeBy(6_000)
        phone.link.opened(); phone.ask(1, "01")
        assertEquals(1, phone.all().size)
    }

    @Test fun eachOfTwoWatchesIsShownItOnce() = runTest {
        val show = WatchShow(backgroundScope) { true }
        val phones = List(2) { Phone(this, show = show) }
        val done = async { show.show(wish) }
        for ((i, phone) in phones.withIndex()) {
            advanceTimeBy(2_000)
            phone.link.opened(); phone.ask(1, "01")
            assertEquals("watch $i", listOf("c1", "cc"), phone.all().map { it.take(2) })
        }
        assertTrue(done.await())
    }

    @Test fun itIsGivenUpWhenNoWatchSpeaks() = runTest {
        val silent = WatchShow(backgroundScope) { true }
        val phone = Phone(this, show = silent)
        assertFalse(silent.show(wish))
        assertEquals(15_000, currentTime)
        // A watch that opens after that is left as it is.
        phone.link.opened(); phone.ask(1, "01")
        assertEquals(listOf("c1"), phone.all().map { it.take(2) })
        // None can be reached, as without the Pebble app.
        assertFalse(WatchShow(backgroundScope) { false }.show(wish))
        assertEquals(15_000, currentTime)
    }

    @Test fun aPebbleAppThatNeverAnswersIsNotWaitedFor() = runTest {
        val show = WatchShow(backgroundScope) { awaitCancellation() }
        val phone = Phone(this, show = show)
        assertEquals(false, withTimeoutOrNull(60_000) { show.show(wish) })
        assertEquals(15_000, currentTime)
        phone.link.opened(); phone.ask(1, "01")
        assertEquals(listOf("c1"), phone.all().map { it.take(2) })
        phone.link.closed()
        // The watch can have opened all the same.
        val done = async { show.show(wish) }
        advanceTimeBy(5_000)
        phone.link.opened(); phone.ask(1, "01")
        assertEquals("cc", phone.all().last().take(2))
        assertTrue(done.isCompleted && done.await())
    }

    @Test fun itDoesNotNeedTheScreenThatItWasAskedOn() = runTest {
        val show = WatchShow(backgroundScope) { true }
        val phone = Phone(this, show = show)
        val screen = launch { show.show(wish) }
        advanceTimeBy(1_000)
        screen.cancel()
        phone.link.opened(); phone.ask(1, "01")
        assertEquals("cc", phone.all().last().take(2))
        // Nor does it wait for the next watch app that opens, on another day.
        val late = launch { show.show(WatchShow.Wish.of(SavedRoute("r3", "Late", emptyList(), emptyList(), 0, 0))) }
        phone.link.closed()
        advanceTimeBy(1_000)
        late.cancel()
        advanceTimeBy(20_000)
        phone.link.opened(); phone.ask(1, "01")
        assertEquals("c1", phone.all().last().take(2))
    }

    @Test fun oneThatWentOutOfReachIsOpenedAgain() = runTest {
        var opened = 0
        lateinit var phone: Phone
        val show = WatchShow(backgroundScope) { opened++; phone.take = { Sent.TAKEN }; phone.ask(1, "01"); true }
        phone = Phone(this, show = show).opened()
        phone.ask(1, "01")
        phone.all()
        // Its app is open, by all that is known here, and nothing arrives there.
        phone.take = { Sent.FAILED }
        assertTrue(show.show(wish))
        assertEquals(1, opened)
        assertTrue(currentTime in 4_000..6_000)
    }

    @Test fun aSecondWishTakesThePlaceOfTheFirst() = runTest {
        val show = WatchShow(backgroundScope) { true }
        val phone = Phone(this, show = show)
        val other = WatchShow.Wish.of(SavedRoute("r2", "Other", emptyList(), emptyList(), 0, 0))
        val first = async { show.show(wish) }
        advanceTimeBy(1_000)
        val second = async { show.show(other) }
        advanceTimeBy(1_000)
        phone.link.opened(); phone.ask(1, "01")
        assertEquals("cc " + other.bytes().toHexString(), phone.all().last())
        assertTrue(second.await())
        // Nothing is to be said of it.
        assertTrue(first.await())
    }

    @Test fun aGateThatIsSlowHoldsUpOneMessageOnly() = runTest {
        val phone = Phone(this).opened()
        phone.library.rows = { delay(2_000); listOf(row(1)) }
        val gate = CompletableDeferred<Sent>()
        phone.ask(0x44, "02")
        runCurrent()
        phone.take = { gate.await() }
        phone.ask(0x43, "0301000000")
        advanceTimeBy(3_000)
        phone.ask(0x44, "02")
        gate.complete(Sent.TAKEN)
        advanceTimeBy(2_100)
        // The second question took the place of the first, whose answer was not yet on its way.
        assertEquals(listOf("c3", "c4"), phone.all().map { it.take(2) })
    }
}
