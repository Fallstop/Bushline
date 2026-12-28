package nz.bushline.app.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The watch app and this one name each other. */
class WatchAppTest {
    private fun app(path: String): JsonObject = Json.parseToJsonElement(File("../pebble/$path/pebble.json").readText()).jsonObject.getValue("pebble").jsonObject

    @Test fun theWatchAppNamesThisAppAloneAndCanDoWithoutIt() {
        val watch = app("app")
        assertEquals(WatchLinkService.WATCH_APP.toString(), watch.getValue("uuid").jsonPrimitive.content)
        // The Pebble app drops every message until each package in the list is allowed, so a build for tests must not be there.
        assertEquals("""{"android":{"required":false,"apps":[{"package":"nz.bushline.app"}]}}""", watch.getValue("companionApp").toString())
        // They are numbered from 10000 in this order.
        assertEquals(listOf("Type", "Body", "Room"), watch.getValue("messageKeys").jsonArray.map { it.jsonPrimitive.content })
    }

    /** It is open all day, and would keep this app running. */
    @Test fun theWatchfaceDoesNot() = assertEquals(null, app("watchface")["companionApp"])
}
