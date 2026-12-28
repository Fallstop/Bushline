package nz.bushline.app.watch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** The body of the first golden message of [type], which both sides of the link are held to. */
fun golden(type: Int, name: String = ""): String = Json.parseToJsonElement(File("../pebble/test/golden/link.json").readText()).jsonArray.map { it.jsonObject }
    .first { it.getValue("type").jsonPrimitive.content == "%02x".format(type) && name in it.getValue("name").jsonPrimitive.content }
    .getValue("hex").jsonPrimitive.content

/** A walk that does as the test says. */
class FakeWalk(walk: WalkNow? = WalkNow(WalkNow.NONE, false, 0, 0, 0)) : WatchWalk {
    val state = MutableStateFlow(walk)
    var steered = mutableListOf<Pair<Int, Int>>()
    var steer: suspend (what: Int, started: Int) -> Boolean = { _, _ -> true }
    var route: suspend (from: Int, id: Int) -> WalkRoute = { _, _ -> WalkRoute.None(WatchMessage.GONE) }

    override fun now() = state.value
    override val changes = state.filterNotNull().map { }
    override suspend fun steer(what: Int, started: Int): Boolean { steered += what to started; return steer.invoke(what, started) }
    override suspend fun route(from: Int, id: Int) = route.invoke(from, id)
}

/** A Library that does as the test says. It has not been read at first. */
class FakeLibrary(read: Boolean = false) : WatchLibrary {
    override val ready = MutableStateFlow(read)
    override var number: Int? = null
    var rows: suspend () -> List<WatchRow> = { emptyList() }
    var route: suspend (from: Int, id: Int) -> WalkRoute = { _, _ -> WalkRoute.None(WatchMessage.GONE) }

    override suspend fun rows() = rows.invoke()
    override suspend fun route(from: Int, id: Int) = route.invoke(from, id)
    override suspend fun count() = Unit
    var has: suspend (Gift) -> Boolean = { true }
    override suspend fun has(gift: Gift) = has.invoke(gift)
    override suspend fun take(gift: Gift, bytes: ByteArray) = Taken.NEVER
}

/** The link of a phone whose time is the test's. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.link(tiles: WatchTiles, walk: WatchWalk = FakeWalk(), library: WatchLibrary = FakeLibrary(), parts: LineParts = LineParts(File("none")),
                   show: WatchShow = WatchShow(backgroundScope) { false }, allowed: (Boolean) -> Unit = {}, log: (String) -> Unit = {}, life: CoroutineScope = backgroundScope, send: suspend (type: Int, body: ByteArray) -> Sent) =
    WatchLink(life, tiles, StandardTestDispatcher(testScheduler), allowed, { currentTime }, log, walk, library, parts, show, send)
