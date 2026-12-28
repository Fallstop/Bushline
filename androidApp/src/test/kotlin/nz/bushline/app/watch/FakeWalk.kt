package nz.bushline.app.watch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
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
