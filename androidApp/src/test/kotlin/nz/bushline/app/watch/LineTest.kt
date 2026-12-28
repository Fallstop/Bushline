package nz.bushline.app.watch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.watch.WristWalk
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** LINE between a real Library and a pretended script, with a watch between them that loses what the test says. */
@OptIn(ExperimentalCoroutinesApi::class)
class LineTest {
    @get:Rule val temp = TemporaryFolder()
    private val started = 1_766_900_000
    private var library = 0
    private val root get() = File(temp.root, "phone$library")
    private val parts get() = File(root, "watch/line").list().orEmpty().toList()

    /** A process of the phone, which begins with what the last one left on the disk. */
    private inner class Phone(private val test: TestScope, val script: FakeScript, disk: DurableFiles = DurableFiles()) {
        private val life = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        private val worker = StandardTestDispatcher(test.testScheduler)
        val store = LibraryStore(File(root, "library"), File(root, "recordings").apply { mkdirs() }, life, worker, disk) { null }.also { it.start() }
        val walk = FakeWalk()
        private val tiles = object : WatchTiles {
            override val holding = MutableStateFlow(Holding(0, 0))
            override fun tile(key: TileKey): WatchTile { return WatchTile.Drawn(ByteArray(900)) }
        }
        val sent = mutableListOf<Pair<Long, String>>()
        val log = mutableListOf<String>()
        /** What becomes of the message with this number, in either direction. True if it goes through. */
        var relay: (Int) -> Boolean = { true }
        var messages = 0
        var take: suspend (type: Int) -> Sent = { Sent.TAKEN }
        private var open = false
        val link = test.link(tiles, walk, PhoneLibrary(store, WalkRoutes(life, WatchStays({ null }, { null }, { null }), { _, _ -> null }, { test.currentTime })) { 77 },
            LineParts(File(root, "watch/line")), log = log::add, life = life) { type, body ->
            sent += test.currentTime to "%02x ".format(type) + body.toHexString()
            take(type).also { if (it == Sent.TAKEN && type == 0xcb && relay(++messages)) { pass(0x0b, body); script.answer(body).forEach(::offer) } }
        }

        fun offer(body: ByteArray) { if (open && relay(++messages)) pass(0x4b, body) }
        /** As fast as the watch can. Whatever it says is heard by both. */
        private fun pass(type: Int, body: ByteArray) { life.launch { delay(50); if (open) link.heard(type, body, 1900) } }
        fun opens() = apply { open = true; link.opened(); test.runCurrent() }
        fun closes() = apply { open = false; link.closed() }
        fun dies() = apply { open = false; life.cancel() }
        fun waits(ms: Long = 120_000) = apply { test.advanceTimeBy(ms) }
        val lines get() = sent.filter { it.second.startsWith("cb") }.map { it.second.drop(3) }
        val walks get() = store.walks.value.map { it.title to it.fixCount }
        val routes get() = store.state.value.routes.map { it.name }
    }

    private fun u32(value: Int) = WatchLink.bytes(4).putInt(value).array().toHexString()

    @Test fun takesAllThatIsOfferedAndSaysSo() = runTest {
        val script = FakeScript(FakeScript.walk(started + 9000, "Long day", 500), FakeScript.route(0x89abcdef.toInt()), FakeScript.walk(started))
        val phone = Phone(this, script).opens().waits()
        assertEquals(listOf("Long day" to 500, "Loop" to 60), phone.walks)
        assertEquals(listOf("Ridge"), phone.routes)
        assertEquals(77L, phone.store.state.value.routes.single().imported?.importedMillis)
        val number = phone.store.number!!
        assertEquals(script.things.map { it.id }.toSet(), script.has(number))
        assertEquals("00${u32(number)}", phone.lines.first())
        assertEquals(1, phone.lines.count { it.startsWith("00") })
        assertEquals(emptyList<String>(), parts)
        // One request follows the other without a pause.
        assertTrue(phone.sent.last().first - phone.sent.first { "cb 01" in it.second }.first < 1_000)
        // The next time there is one question, and nothing to say after it.
        phone.closes().sent.clear()
        phone.opens().waits()
        assertEquals(listOf("00${u32(number)}"), phone.lines)
    }

    @Test fun bytesAreAsTheScriptReadsThem() = runTest {
        val phone = Phone(this, FakeScript()).opens().waits(3_000)
        phone.link.heard(0x4b, golden(0x8b).hexToByteArray(), 1900)
        phone.waits(100)
        assertEquals("01" + u32(0x6951bf80) + "00000000" + "01", phone.lines.last())
        // A longer one, of which the first piece came.
        phone.link.heard(0x4b, golden(0x8b).replace("64000000", "d0070000").hexToByteArray(), 1900)
        phone.waits(6_000)
        phone.link.heard(0x4b, ("01" + u32(0x6951bf80) + "00000000" + "07".repeat(200)).hexToByteArray(), 1900)
        phone.waits(6_000)
        assertEquals(golden(0xcb), phone.lines.last())
    }

    /** For each message in either direction, all that can happen to it and to those who send it. */
    @Test fun nothingIsLostOrTakenTwiceWhereverItIsInterrupted() = runTest(timeout = kotlin.time.Duration.parse("2m")) {
        val things = arrayOf(FakeScript.walk(started, count = 300), FakeScript.route(5))
        val last = Phone(this, FakeScript(*things)).opens().waits().messages
        assertTrue("$last messages", last >= 15)
        for (how in listOf("lost", "closed", "closed after", "killed", "killed after")) for (at in 1..last) {
            library++
            val script = FakeScript(*things)
            var phone = Phone(this, script)
            phone.relay = { number ->
                if (number == at) when (how) {
                    "closed", "closed after" -> phone.closes()
                    "killed", "killed after" -> phone.dies()
                }
                number != at || how.endsWith("after")
            }
            phone.opens().waits()
            val case = "$how at message $at"
            // What is lost is said or asked for again in the same visit.
            if (how == "lost") assertEquals(case, 2 to setOf(started, 5), phone.walks.size + phone.routes.size to script.has(phone.store.number!!))
            if (how.startsWith("killed")) phone = Phone(this, script) else phone.closes().relay = { true }
            phone.opens().waits()
            assertEquals(case, listOf("Loop" to 300) to listOf("Ridge"), phone.walks to phone.routes)
            assertEquals(case, setOf(started, 5), script.has(phone.store.number!!))
            assertEquals(case, emptyList<String>(), parts)
            phone.dies()
        }
    }

    @Test fun whatHasComeIsNotAskedForAgainOnAnotherDay() = runTest {
        val script = FakeScript(FakeScript.walk(started, count = 500))
        val first = Phone(this, script)
        first.relay = { if (it == 12) first.dies(); it < 12 }
        first.opens().waits()
        val here = File(root, "watch/line").listFiles()!!.single().length().toInt()
        assertTrue(here in 800..2000)
        val second = Phone(this, script).opens().waits()
        assertEquals("01" + u32(started) + u32(here), second.lines.first { it.startsWith("01") }.dropLast(2))
        assertEquals(listOf("Loop" to 500), second.walks)
    }

    @Test fun bytesThatChangedOnTheWayAreAskedForAnewAndOnlyAFewTimes() = runTest {
        val script = FakeScript(FakeScript.walk(started))
        var bad = 1
        script.garble = { piece -> if (bad-- > 0) piece.copyOf().also { it[5]++ } else piece }
        val phone = Phone(this, script).opens().waits()
        assertEquals(listOf("Loop" to 60), phone.walks)
        assertEquals(2, phone.lines.count { it.startsWith("00") })

        library++
        bad = Int.MAX_VALUE
        val never = Phone(this, script).opens().waits(600_000)
        assertEquals(emptyList<Any>(), never.walks)
        assertEquals(emptySet<Int>(), script.has(never.store.number!!))
        assertEquals(3, never.lines.count { it.startsWith("01") && it.substring(10, 18) == "00000000" })
        assertEquals(emptyList<String>(), parts)
        // But the next time.
        bad = 0
        never.closes().opens().waits()
        assertEquals(listOf("Loop" to 60), never.walks)
    }

    @Test fun aThingThatChangedWhileItCameIsTakenAsItIsNow() = runTest {
        val script = FakeScript(FakeScript.walk(started, "Old name", 300))
        val phone = Phone(this, script)
        phone.relay = { number ->
            if (number == 5) script.things[0] = FakeScript.walk(started, "New name", 310)
            true
        }
        phone.opens().waits()
        assertEquals(listOf("New name" to 310), phone.walks)
        assertEquals(emptyList<String>(), parts)

        // With the script's word for it, in the middle of the old one.
        library++
        val told = FakeScript(FakeScript.walk(started, "Old name", 300))
        val other = Phone(this, told)
        other.relay = { number ->
            if (number == 5) { told.things[0] = FakeScript.walk(started, "New name", 310); told.offers().forEach(other::offer) }
            true
        }
        other.opens().waits()
        assertEquals(listOf("New name" to 310), other.walks)
        assertEquals(emptyList<String>(), parts)
    }

    @Test fun fullDisksKeepWhatTheyHaveAndTheScriptIsNotTold() = runTest {
        val script = FakeScript(FakeScript.walk(started), FakeScript.route(5))
        // No room for a piece: there is a file where the folder is to be.
        File(root, "watch").mkdirs()
        val block = File(root, "watch/line").apply { writeText("") }
        val phone = Phone(this, script).opens().waits()
        assertEquals(emptySet<Int>(), script.has(phone.store.number!!))
        assertTrue(phone.lines.size < 5)
        phone.dies()
        block.delete()
        // Room for the pieces, and none for what is made of them.
        val full = Phone(this, script, object : DurableFiles() {
            override fun move(source: File, target: File) = if (target.name == "watch.txt") super.move(source, target) else throw IOException("No space left on device")
        }).opens().waits()
        assertEquals(emptySet<Int>(), script.has(full.store.number!!))
        assertEquals(2, parts.size)
        full.dies()
        val next = Phone(this, script).opens().waits()
        assertEquals(listOf("Loop" to 60) to listOf("Ridge"), next.walks to next.routes)
        // They had come already.
        assertEquals(0, next.lines.count { it.startsWith("01") })
        assertEquals(emptyList<String>(), parts)
    }

    @Test fun whatCanNeverBeTakenIsDoneWithAndALaterKindIsLeft() = runTest {
        val script = FakeScript(FakeScript.walk(started, "Nepal", east = 9_000_000), FakeScript.Thing(6, Gift.ROUTE, byteArrayOf(1, 2, 3)), FakeScript.walk(-5, "Year 2106", count = 3).let {
            FakeScript.Thing(7, 9, it.bytes) }, FakeScript.Thing(8, Gift.WALK, byteArrayOf(2, 0, 0)), FakeScript.Thing(9, Gift.WALK, ByteArray(0)), FakeScript.route(5))
        val phone = Phone(this, script).opens().waits()
        assertEquals(setOf(started, 6, 9, 5), script.has(phone.store.number!!))
        assertEquals(emptyList<Any>() to listOf("Ridge"), phone.walks to phone.routes)
        // Of another version: the bytes wait for a later one of this app.
        assertEquals(1, parts.size)
        assertEquals(emptyList<String>(), File(root, "recordings").list()!!.toList())
        assertEquals(1, phone.lines.count { it.startsWith("00") })
    }

    @Test fun theUserHasTheLastWordAndEachPhoneItsOwnNumber() = runTest {
        val script = FakeScript(FakeScript.walk(started))
        val phone = Phone(this, script).opens().waits()
        val number = phone.store.number!!
        phone.store.deleteWalk("watch-$started")
        // The script lost what it was told.
        val forgetful = FakeScript(FakeScript.walk(started))
        val again = Phone(this, forgetful).opens().waits()
        assertEquals(emptyList<Any>(), again.walks)
        assertEquals(setOf(started), forgetful.has(number))
        assertEquals(0, again.lines.count { it.startsWith("01") })
        // Another phone, or this one after Bushline was installed anew.
        library++
        val other = Phone(this, script).opens().waits()
        assertEquals(listOf("Loop" to 60), other.walks)
        assertNotEquals(number, other.store.number)
        assertEquals(setOf(started), script.has(other.store.number!!))
    }

    @Test fun aFullListIsFollowedByAnother() = runTest {
        val script = FakeScript(*Array(33) { FakeScript.walk(started - it * 1000, "Walk $it", 5) })
        val phone = Phone(this, script).opens().waits(600_000)
        assertEquals(33, phone.walks.size)
        assertEquals(3, phone.lines.count { it.startsWith("00") })
    }

    @Test fun aWalkThatHasJustEndedIsOfferedUnasked() = runTest {
        val script = FakeScript()
        val phone = Phone(this, script).opens().waits(3_600_000)
        assertEquals(1, phone.lines.size)
        script.things += FakeScript.walk(started)
        script.offers().forEach(phone::offer)
        phone.waits(10_000)
        assertEquals(listOf("Loop" to 60), phone.walks)
        assertEquals(1, phone.lines.count { it.startsWith("00") })
    }

    @Test fun aScriptThatKnowsNothingOfItIsAskedThreeTimes() = runTest {
        val phone = Phone(this, FakeScript())
        phone.script.deaf = true
        phone.opens().waits(3_600_000)
        assertEquals(3, phone.lines.size)
        // A watch that passes nothing on is told each time again, and then left alone too.
        phone.closes().relay = { false }
        phone.sent.clear()
        phone.opens().waits(3_600_000)
        assertEquals(9, phone.lines.size)
    }

    @Test fun theNextWordWaitsUntilTheLastOneIsPassedOn() = runTest {
        val phone = Phone(this, FakeScript(*Array(5) { FakeScript.walk(started + it * 1000, "Walk $it") }))
        // The watch passes one on in 50 ms, and drops what comes before that is done.
        var last = -100L
        var free = true
        phone.relay = { free }
        phone.take = { type -> if (type == 0xcb) { free = currentTime - last >= 50; last = currentTime }; Sent.TAKEN }
        phone.opens().waits(3_000)
        assertEquals(5, phone.walks.size)
        assertEquals(phone.lines.distinct(), phone.lines)
        assertEquals(5, phone.script.has(phone.store.number!!).size)
    }

    @Test fun allElseGoesFirst() = runTest {
        val script = FakeScript(FakeScript.walk(started, count = 500))
        val phone = Phone(this, script).opens()
        phone.take = { type -> if (type == 0xcb) delay(300); Sent.TAKEN }
        // The watch asks for tiles every 700 ms, as while the user moves the map.
        repeat(20) { advanceTimeBy(700); phone.link.heard(0x43, "0301000000".hexToByteArray(), 1900) }
        assertEquals(emptyList<String>(), phone.lines)
        phone.walk.route = { _, _ -> delay(4_000); WalkRoute.None(4) }
        phone.link.heard(0x46, "0578563412".hexToByteArray(), 1900)
        advanceTimeBy(4_000)
        assertEquals(emptyList<String>(), phone.lines)
        advanceTimeBy(1_000)
        assertEquals("cf 0604", phone.sent.last { !it.second.startsWith("cb") }.second)
        assertTrue(phone.lines.isNotEmpty())
        // A question for the script takes the watch's time too, and one in the midst of it all has its answer next.
        val asked = currentTime
        phone.link.heard(0x03, "0301000000".hexToByteArray(), 1900)
        val before = phone.sent.size
        advanceTimeBy(900)
        assertEquals(emptyList<Any>(), phone.sent.drop(before))
        phone.waits(5_000)
        assertTrue(phone.sent.drop(before).first { it.second.startsWith("cb") }.first >= asked + 1_000)
        phone.waits()
        assertEquals(listOf("Loop" to 500), phone.walks)
    }

    @Test fun readyNamesItOnceTheLibraryIsReadAndDoesNotWaitForIt() = runTest {
        val gate = CompletableDeferred<Unit>()
        val phone = Phone(this, FakeScript())
        phone.take = { type -> if (type == 0xc1) gate.await(); Sent.TAKEN }
        phone.opens()
        assertEquals(1, phone.sent.size)
        gate.complete(Unit)
        phone.waits(500)
        val bits = phone.sent.filter { it.second.startsWith("c1") }.map { WatchLink.int(it.second.drop(3).hexToByteArray(), 5) }
        val library = (1 shl 18) or (1 shl 25) or (1 shl 28)
        assertEquals(library or (1 shl 11), bits.last() and (library or (1 shl 11)))
    }

    @Test fun partsAreForgottenAfterAMonth() {
        var now = 1_000_000_000_000
        val dir = File(temp.root, "line")
        val parts = LineParts(dir) { now }
        val (old, new) = listOf(1, 2).map { Gift(it, Gift.WALK, 500, 9) }
        for (gift in listOf(old, new)) assertEquals(200, parts.add(gift, 0, ByteArray(209), 9))
        val month = 30 * 24 * 3_600_000L
        dir.listFiles()!!.forEach { it.setLastModified(now - if (it.name.startsWith("0-00000001")) month + 1000 else month - 1000) }
        parts.sweep()
        assertEquals(listOf(0, 200), listOf(old, new).map(parts::length))
        // Not what follows, or more than there is.
        assertEquals(200, parts.add(new, 0, ByteArray(209), 9))
        assertEquals(200, parts.add(new, 400, ByteArray(109), 9))
        assertEquals(200, parts.add(new, 200, ByteArray(400), 9))
        assertNull(parts.whole(new))
        assertEquals(0, parts.length(new))
    }

    @Test fun aWalkIsReadAsTheScriptWritesIt() {
        val walk = WristWalk.decode(FakeScript.walk(started, count = 3).bytes)
        assertEquals(listOf(started + 1L, started + 2L, started + 3L), walk.points.map { it.time })
        assertEquals(listOf(100, 100, 99), walk.points.map { it.height })
    }
}
