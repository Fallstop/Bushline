package nz.bushline.app.watch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class WatchLinkTest {
    private val ready = Holding(0x12345678, 0x108)
    /** The four messages both sides are held to. */
    private val golden = Json.parseToJsonElement(File("../pebble/test/golden/link.json").readText()).jsonArray.associate {
        val one = it.jsonObject
        one.getValue("type").jsonPrimitive.content.toInt(16) to one.getValue("hex").jsonPrimitive.content
    }

    /** A phone with some tiles and the watch at the other end. [take] says what becomes of each message. */
    private class Phone(test: TestScope, override val holding: Flow<Holding>, private val has: Map<TileKey, WatchTile> = emptyMap()) : WatchTiles {
        val sent = mutableListOf<String>()
        val times = mutableListOf<Long>()
        val allowed = mutableListOf<Boolean>()
        val log = mutableListOf<String>()
        var take: suspend () -> Sent = { Sent.TAKEN }
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val link = WatchLink(test.backgroundScope, this, dispatcher, { if (allowed.lastOrNull() != it) allowed += it }, { test.currentTime }, log::add) { type, body ->
            sent += "%02x ".format(type) + body.toHexString()
            times += test.currentTime
            take()
        }

        override fun tile(key: TileKey) = has[key] ?: WatchTile.NotHere
        fun ask(type: Int, body: String = "", room: Int? = 1900) = link.heard(type, body.hexToByteArray(), room)
        fun all(): List<String> = sent.toList().also { sent.clear(); times.clear() }
    }

    private fun drawn(size: Int, fill: Int = size) = WatchTile.Drawn(ByteArray(size) { fill.toByte() })
    private fun keys(vararg x: Int) = x.joinToString("") { "03%02x000000".format(it) }
    private fun row(vararg tiles: WatchTile) = tiles.withIndex().associate { (x, tile) -> TileKey(3, x, 0) to tile }

    @Test fun speaksAsTheWatchDoes() = runTest {
        val first = TileKey(0, 2382, 6163)
        val second = TileKey(3, 297, 770)
        val both = Phone(this, MutableStateFlow(ready), mapOf(first to WatchTile.Drawn("aabbcc".hexToByteArray()), second to WatchTile.Sea))
        both.link.opened()
        both.ask(0x43, golden.getValue(0x43))
        runCurrent()
        assertEquals(listOf("c1 ${golden[0xc1]}", "c3 ${golden[0xc3]}"), both.all())

        val one = Phone(this, MutableStateFlow(ready), mapOf(first to WatchTile.Drawn("aabbcc".hexToByteArray())))
        one.ask(0x43, golden.getValue(0x43))
        runCurrent()
        assertEquals(listOf("c1 ${golden[0xc1]}", "c3 004e0913180300aabbcc", "cf ${golden[0xcf]}"), one.all())
    }

    @Test fun saysReadyWhenOpenedAndToHelloAndWhenItsAnswersChange() = runTest {
        val holding = MutableStateFlow(Holding(0, 0))
        val phone = Phone(this, holding)
        phone.link.opened()
        runCurrent()
        assertEquals(listOf("c1 010000000000000000"), phone.all())
        phone.ask(1, "01")
        runCurrent()
        assertEquals(1, phone.all().size)
        // A question for the script, and one more: nothing to say to either.
        phone.ask(3, keys(1)); phone.ask(4, "00")
        runCurrent()
        assertEquals(emptyList<String>(), phone.all())
        holding.value = ready
        runCurrent()
        assertEquals(listOf("c1 ${golden[0xc1]}"), phone.all())
        holding.value = ready.copy(edition = 1)
        runCurrent()
        assertEquals(listOf("c1 010100000008010000"), phone.all())
    }

    @Test fun anythingHeardOpensTheLinkForAProcessThatIsNew() = runTest {
        val phone = Phone(this, MutableStateFlow(ready))
        phone.ask(7, "01")
        runCurrent()
        assertEquals(listOf("c1 ${golden[0xc1]}"), phone.all())
        phone.link.closed()
        phone.ask(3)
        runCurrent()
        assertEquals(1, phone.all().size)
    }

    @Test fun waitsUntilThePhoneHasLookedAtItsFiles() = runTest {
        val holding = MutableSharedFlow<Holding>()
        val phone = Phone(this, holding, row(drawn(1)))
        phone.link.opened()
        phone.ask(0x43, keys(0))
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), phone.all())
        holding.emit(ready)
        runCurrent()
        assertEquals(listOf("c1", "c3"), phone.all().map { it.take(2) })
    }

    @Test fun aHelloOnTheWayOfAReadyIsAnsweredToo() = runTest {
        val phone = Phone(this, MutableStateFlow(ready))
        val gate = CompletableDeferred<Sent>()
        phone.take = { gate.await() }
        phone.link.opened()
        runCurrent()
        phone.ask(1, "01")
        runCurrent()
        assertEquals(1, phone.sent.size)
        gate.complete(Sent.TAKEN)
        runCurrent()
        assertEquals(2, phone.all().size)
    }

    @Test fun sendsAsManyTilesAsFitInTheOrderAskedAndOneMessageAtATime() = runTest {
        val phone = Phone(this, MutableStateFlow(ready), row(drawn(20), drawn(30), WatchTile.NotHere, drawn(36), WatchTile.Sea, drawn(94), WatchTile.Drawn(ByteArray(0))))
        phone.ask(0x43, keys(1, 0, 2, 3, 4, 5, 6), room = 100)
        val gates = ArrayDeque<CompletableDeferred<Sent>>()
        phone.take = { CompletableDeferred<Sent>().also(gates::add).await() }
        runCurrent()
        val lengths = mutableListOf<List<Int>>()
        while (gates.isNotEmpty()) {
            assertEquals(1, gates.size)
            phone.all().single().split(' ').let { (type, body) -> if (type == "c3") lengths += tiles(body) else if (type == "cf") assertEquals("0303", body) }
            gates.removeFirst().complete(Sent.TAKEN)
            runCurrent()
        }
        // 94 and its head are one more than the room, and a tile with nothing in it must not pass for sea.
        assertEquals(listOf(listOf(30, 20, 0).dropLast(1), listOf(36, 0)), lengths)
        assertEquals("TILES of 7: 4 sent, 3 not here, 116 bytes in 3 messages, all in 0 ms", phone.log.last())
    }

    @Test fun sendsWhatIsReadyWhenTheNextTilesAreSlow() {
        var now = 0L
        val slow = object : WatchTiles {
            override val holding = MutableStateFlow(ready)
            override fun tile(key: TileKey): WatchTile {
                now += if (key.x < 4) 400 else 5_000
                return if (key.x == 0) WatchTile.NotHere else WatchTile.Drawn(ByteArray(10), if (key.x == 1) "new" else "old")
            }
        }
        val question = WatchQuestion(3, keys(0, 1, 2, 3, 4, 5, 6).hexToByteArray(), 0)
        val messages = generateSequence { question.next(slow, 1900) { now }?.also(question::taken) }.toList()
        assertEquals(listOf(2, 2, 1, 1, 0), messages.map { it.tiles })
        assertEquals("TILES of 7: 6 sent, 1 not here, 104 bytes in 5 messages, 1 drawn from new, 5 drawn from old", "$question")
    }

    /** A newer question takes its place, and it is logged, on another thread than the one that draws for it. */
    @Test fun drawingChangesNothingOfWhatIsLogged() {
        val during = mutableSetOf<String>()
        lateinit var question: WatchQuestion
        val tiles = object : WatchTiles {
            override val holding = MutableStateFlow(ready)
            override fun tile(key: TileKey) = WatchTile.Drawn(ByteArray(10), "new").also { during += "$question" }
        }
        question = WatchQuestion(3, keys(0, 1, 2).hexToByteArray(), 0)
        val message = question.next(tiles, 1900) { 0 }!!
        assertEquals(setOf("TILES of 3: 0 sent, 0 not here, 0 bytes in 0 messages"), during)
        question.taken(message)
        assertEquals("TILES of 3: 3 sent, 0 not here, 51 bytes in 1 messages, 3 drawn from new", "$question")
    }

    /** The lengths of the tiles in an answer. */
    private fun tiles(hex: String): List<Int> {
        val body = hex.hexToByteArray()
        var at = 0
        return buildList { while (at < body.size) { val size = body[at + 5].toInt() and 255; add(size); at += 7 + size } }
    }

    @Test fun aNewQuestionTakesThePlaceOfTheLastOfItsType() = runTest {
        val phone = Phone(this, MutableStateFlow(ready), row(drawn(50, 1), drawn(50, 2), drawn(50, 3)))
        phone.link.opened()
        runCurrent()
        phone.all()
        val gate = CompletableDeferred<Sent>()
        phone.take = { gate.await() }
        phone.ask(0x43, keys(0, 1), room = 60)
        runCurrent()
        phone.ask(0x43, keys(2), room = 60)
        runCurrent()
        gate.complete(Sent.TAKEN)
        runCurrent()
        assertEquals(listOf("0300000000", "0302000000"), phone.all().map { it.substring(3, 13) })
    }

    @Test fun tilesToSeeGoBeforeTilesToKeep() = runTest {
        val phone = Phone(this, MutableStateFlow(ready), row(drawn(50), drawn(50), drawn(50)))
        phone.link.opened()
        runCurrent()
        phone.all()
        val gate = CompletableDeferred<Sent>()
        phone.take = { gate.await() }
        phone.ask(0x48, keys(0, 1, 9), room = 60)
        runCurrent()
        phone.ask(0x43, keys(2, 9), room = 60)
        gate.complete(Sent.TAKEN)
        runCurrent()
        assertEquals(listOf("c8 0300", "c3 0302", "cf 0303", "c8 0301", "cf 0803"), phone.all().map { it.take(7) })
    }

    @Test fun triesAFewTimesThenWaitsUntilItHears() = runTest {
        val phone = Phone(this, MutableStateFlow(ready), row(drawn(5)))
        phone.link.opened()
        runCurrent()
        phone.all()
        phone.take = { Sent.FAILED }
        phone.ask(0x43, keys(0))
        advanceTimeBy(3_600_000)
        assertEquals(listOf(0L, 400L, 1200L, 2400L), phone.times)
        assertEquals(1, phone.all().toSet().size)
        phone.take = { Sent.TAKEN }
        phone.ask(2, "00")
        runCurrent()
        assertEquals(listOf("c3"), phone.all().map { it.take(2) })
        assertEquals(listOf(true), phone.allowed)
    }

    @Test fun asksThePebbleAppAgainSlowerEachTimeWhileTheWatchAppIsOpen() = runTest {
        val phone = Phone(this, MutableStateFlow(ready))
        phone.take = { Sent.REFUSED }
        phone.link.opened()
        advanceTimeBy(3_600_000)
        val gaps = phone.times.zipWithNext { a, b -> (b - a) / 1000 }
        assertEquals(listOf(2L, 4, 8, 16, 32, 64, 128, 256, 256), gaps.take(9))
        assertEquals(setOf(256L), gaps.drop(9).toSet())
        assertEquals(listOf(false), phone.allowed)
        assertEquals(setOf("c1 ${golden[0xc1]}"), phone.all().toSet())
        // Opened anew, it is not left to wait as long as at the end of the last visit.
        phone.link.opened()
        advanceTimeBy(10_000)
        assertEquals(listOf(2000L, 4000L), phone.times.zipWithNext { a, b -> b - a })
        phone.all()
        // The user allows it, and the watch says something.
        phone.take = { Sent.TAKEN }
        phone.ask(1, "01")
        runCurrent()
        assertEquals(1, phone.all().size)
        assertEquals(listOf(false, true), phone.allowed)
        phone.take = { Sent.REFUSED }
        phone.link.opened()
        runCurrent()
        phone.link.closed()
        phone.all()
        advanceTimeBy(3_600_000)
        assertEquals(emptyList<String>(), phone.all())
    }

    @Test fun nothingGoesOnOnceTheWatchAppIsClosed() = runTest {
        val holding = MutableStateFlow(ready)
        val phone = Phone(this, holding, row(drawn(50), drawn(50)))
        val gate = CompletableDeferred<Sent>()
        phone.ask(0x43, keys(0, 1), room = 60)
        phone.take = { gate.await() }
        runCurrent()
        phone.link.closed()
        gate.complete(Sent.TAKEN)
        phone.all()
        holding.value = Holding(1, 1)
        advanceTimeBy(3_600_000)
        assertEquals(emptyList<String>(), phone.all())
        // It opens again: READY, and nothing of what it asked before.
        phone.link.opened()
        runCurrent()
        assertEquals(listOf("c1"), phone.all().map { it.take(2) })
    }
}
