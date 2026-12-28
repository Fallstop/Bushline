package nz.bushline.app.watch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** PHONE and ROUTE over the link: what is said, when, and in which order. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkOnTheWristTest {
    private val walking = WalkNow(WalkNow.RECORDING, true, 1_766_900_000, 4321, 0x12345678)

    private inner class Phone(private val test: TestScope, now: WalkNow? = walking) {
        val walk = FakeWalk(now)
        val sent = mutableListOf<String>()
        val times = mutableListOf<Long>()
        var take: suspend () -> Sent = { Sent.TAKEN }
        private val tiles = object : WatchTiles {
            override val holding = MutableStateFlow(Holding(0x12345678, 0x108))
            override fun tile(key: TileKey) = WatchTile.Drawn(ByteArray(3) { 9 })
        }
        val link = WatchLink(test.backgroundScope, tiles, StandardTestDispatcher(test.testScheduler), {}, { test.currentTime }, {}, walk) { type, body ->
            sent += "%02x ".format(type) + body.toHexString()
            times += test.currentTime
            take()
        }

        fun ask(type: Int, body: String = "", room: Int? = 4101) = link.heard(type, body.hexToByteArray(), room)
        /** What was sent since the last time. */
        fun all(): List<String> { test.runCurrent(); return sent.toList().also { sent.clear(); times.clear() } }
        fun opened() = apply { link.opened(); all() }
    }

    private fun phone(now: WalkNow) = "ca " + now.bytes().toHexString()
    private fun ready(bits: String) = "c1 0178563412$bits"

    @Test fun bytesAreAsTheWatchReadsThem() = runTest {
        assertEquals(golden(0xca), walking.bytes().toHexString())
        val phone = Phone(this).opened()
        phone.walk.steer = { _, _ -> false }
        phone.ask(0x4a, golden(0x4a))
        assertEquals(listOf("cf ${golden(0xcf, "only on the phone")}"), phone.all())
        assertEquals(listOf(PhoneTopic.PAUSE to 1_766_900_000), phone.walk.steered)
    }

    @Test fun saysTheWalkRightAfterReadyAndNothingBeforeItHasLookedForOne() = runTest {
        val phone = Phone(this, null)
        phone.link.opened()
        phone.ask(0x4a, "0000000000")
        phone.ask(0x43, "0300000000")
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), phone.all())
        val stopped = walking.copy(state = WalkNow.STOPPED)
        phone.walk.state.value = stopped
        // The way back, bit 27, is only for a walk that is under way.
        assertEquals(listOf(ready("08050020"), phone(stopped), "c3 03000000000300090909"), phone.all())
        phone.ask(1, "01")
        assertEquals(listOf(ready("08050020"), phone(stopped)), phone.all())
    }

    @Test fun theBitForTheWayBackComesAndGoesWithTheWalk() = runTest {
        val none = WalkNow(WalkNow.NONE, false, 0, 0, 0)
        val phone = Phone(this, none)
        phone.link.opened()
        assertEquals(listOf(ready("08050020"), phone(none)), phone.all())
        for ((now, bits) in listOf(walking to "08050028", walking.copy(state = WalkNow.PAUSED) to null, walking.copy(state = WalkNow.STOPPED) to "08050020", none to null)) {
            phone.walk.state.value = now
            assertEquals(listOfNotNull(bits?.let(::ready), phone(now)), phone.all())
        }
    }

    @Test fun metresAreSaidEveryTwelveSecondsAtTheMostAndTheRestAtOnce() = runTest {
        val phone = Phone(this).opened()
        repeat(12) {
            advanceTimeBy(5_000)
            phone.walk.state.value = walking.copy(metres = 4322 + it)
            runCurrent()
        }
        assertEquals(listOf(12_000L, 24_000, 36_000, 48_000, 60_000), phone.times)
        // The newest there is, and not the one that was due first.
        assertEquals(phone(walking.copy(metres = 4323)), phone.sent.first())
        phone.all()
        for (now in listOf(walking.copy(state = WalkNow.PAUSED), walking.copy(route = 7), walking.copy(route = 0, follows = false))) {
            phone.walk.state.value = now
            assertEquals(listOf(phone(now)), phone.all())
        }
        advanceTimeBy(3_600_000)
        assertEquals(emptyList<String>(), phone.all())
        phone.ask(0x4a, "0000000000")
        assertEquals(1, phone.all().size)
    }

    @Test fun aCommandIsAnsweredOnceWithWhatCameOfIt() = runTest {
        val phone = Phone(this).opened()
        val paused = walking.copy(state = WalkNow.PAUSED)
        phone.walk.steer = { _, _ -> delay(700); phone.walk.state.value = paused; delay(300); true }
        phone.ask(0x4a, golden(0x4a))
        // Told meanwhile, the old state would pass for the answer.
        phone.ask(0x4a, "0000000000")
        phone.walk.state.value = walking.copy(route = 7)
        advanceTimeBy(900)
        assertEquals(emptyList<String>(), phone.all())
        advanceTimeBy(200)
        assertEquals(listOf(phone(paused)), phone.all())
    }

    @Test fun twoCommandsInARowAreBothGivenAndTheLastStateIsSaid() = runTest {
        val phone = Phone(this).opened()
        phone.walk.steer = { what, _ -> delay(500L * what); phone.walk.state.value = walking.copy(state = if (what == 1) 2 else 1); true }
        phone.ask(0x4a, "0120c15069")
        phone.ask(0x4a, "0220c15069")
        advanceTimeBy(5_000)
        assertEquals(listOf(1, 2), phone.walk.steered.map { it.first })
        assertEquals(listOf(phone(walking)), phone.all())
    }

    @Test fun whatIsNoCommandChangesNothing() = runTest {
        val phone = Phone(this).opened()
        for (body in listOf("", "01", "01000000", "0420c15069", "ff20c15069")) {
            phone.ask(0x4a, body)
            assertEquals(body, listOf(phone(walking)), phone.all())
        }
        // For the script.
        phone.ask(0x0a, "0320c15069")
        assertEquals(emptyList<String>(), phone.all())
        assertEquals(emptyList<Any>(), phone.walk.steered)
    }

    @Test fun phoneGoesBeforeRouteAndRouteBeforeTiles() = runTest {
        val phone = Phone(this).opened()
        phone.walk.route = { _, _ -> WalkRoute.Found(byteArrayOf(1, 2, 3)) }
        val gate = CompletableDeferred<Sent>()
        phone.take = { gate.await() }
        phone.ask(0x48, "0300000000")
        phone.ask(0x43, "0301000000")
        runCurrent()
        phone.ask(0x46, "0578563412")
        phone.ask(0x4a, "0000000000")
        runCurrent()
        assertEquals(1, phone.sent.size)
        gate.complete(Sent.TAKEN)
        assertEquals(listOf("c3 0301", "ca 0101", "c6 0578", "c8 0300"), phone.all().map { it.take(7) })
    }

    @Test fun tilesDoNotWaitForARouteThatIsBeingMade() = runTest {
        val phone = Phone(this).opened()
        phone.walk.route = { from, id -> delay(3_000); if (from == 5) WalkRoute.Found(byteArrayOf(1)) else WalkRoute.None(4) }
        phone.ask(0x46, "0578563412")
        phone.ask(0x43, "0301000000")
        assertEquals(listOf("c3"), phone.all().map { it.take(2) })
        advanceTimeBy(3_100)
        assertEquals(listOf("c6 057856341201"), phone.all())
        // The rest of a question for the way back is for the script.
        phone.ask(0x46, "0320c15069" + "00".repeat(17))
        advanceTimeBy(3_100)
        assertEquals(listOf("cf 0604"), phone.all())
    }

    @Test fun onlyTheLastRouteAskedForIsAnsweredAndNoneThatIsTooLong() = runTest {
        val phone = Phone(this).opened()
        phone.walk.route = { from, _ -> if (from == 3) awaitCancellation() else WalkRoute.Found(ByteArray(96)) }
        phone.ask(0x46, "0320c15069")
        runCurrent()
        phone.ask(0x46, "0578563412", room = 101)
        assertEquals(listOf(5 + 96), phone.all().map { it.length / 2 - 1 })
        phone.ask(0x46, "0578563412", room = 100)
        assertEquals(listOf("cf 0604"), phone.all())
        phone.ask(0x46, "05785634")
        assertEquals(emptyList<String>(), phone.all())
    }

    @Test fun aRouteThatWasNotTakenIsSentAgainAndNotMadeAgain() = runTest {
        val phone = Phone(this).opened()
        var made = 0
        phone.walk.route = { _, _ -> made++; WalkRoute.Found(byteArrayOf(1)) }
        phone.take = { if (phone.sent.size < 3) Sent.FAILED else Sent.TAKEN }
        phone.ask(0x46, "0578563412")
        advanceTimeBy(60_000)
        assertEquals(List(3) { "c6 057856341201" }, phone.all())
        assertEquals(1, made)
    }

    @Test fun aNewStateIsWorthNewTriesAndAFewMoreMetresAreNot() = runTest {
        val phone = Phone(this).opened()
        phone.take = { Sent.FAILED }
        phone.walk.state.value = walking.copy(state = WalkNow.PAUSED)
        advanceTimeBy(60_000)
        assertEquals(4, phone.all().size)
        phone.walk.state.value = walking.copy(state = WalkNow.PAUSED, metres = 5000)
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), phone.all())
        phone.take = { Sent.TAKEN }
        phone.walk.state.value = walking.copy(metres = 5000)
        assertEquals(listOf(phone(walking.copy(metres = 5000))), phone.all())
    }

    @Test fun nothingOfAVisitIsLeftForTheNext() = runTest {
        val phone = Phone(this).opened()
        val gate = CompletableDeferred<Boolean>()
        phone.walk.steer = { _, _ -> gate.await() }
        phone.walk.route = { _, _ -> delay(1_000); WalkRoute.Found(byteArrayOf(1)) }
        phone.ask(0x4a, "0320c15069")
        phone.ask(0x46, "0578563412")
        runCurrent()
        phone.link.closed()
        phone.walk.state.value = walking.copy(metres = 9)
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), phone.all())
        phone.link.opened()
        gate.complete(false)
        advanceTimeBy(60_000)
        assertEquals(listOf(ready("08050028"), phone(walking.copy(metres = 9))), phone.all())
    }
}
