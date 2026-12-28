package nz.bushline.shared.watch

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import nz.bushline.shared.geo.NztmPoint
import kotlin.test.Test
import kotlin.test.assertEquals

/** A walk that the phone script wrote. */
class GivenTest {
    @Test fun aWalkFromTheScriptIsReadAsItWasMeant() {
        val given = golden("given.json").jsonObject.getValue("walk").jsonObject
        val walk = WristWalk.decode(given.text("hex").hexToByteArray())
        assertEquals(given.text("name"), walk.name)
        assertEquals(listOf("metres", "seconds", "climb", "descent").map { given.number(it).toLong() }, listOf(walk.metres, walk.seconds, walk.climb.toLong(), walk.descent.toLong()))
        assertEquals(given.array("points").map { point ->
            val (time, e, n, height, starts) = point.jsonArray.map { it.jsonPrimitive }
            WristWalk.Point(time.content.toLong(), NztmPoint(e.content.toDouble(), n.content.toDouble()), height.longOrNull?.toInt(), starts.booleanOrNull == true)
        }, walk.points)
    }
}
