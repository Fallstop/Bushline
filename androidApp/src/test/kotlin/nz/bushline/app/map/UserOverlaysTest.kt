package nz.bushline.app.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.NetworkLeg
import nz.bushline.shared.plan.NetworkPiece
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RunKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UserOverlaysTest {
    private val drawing = UserOverlays.RouteGeometry()
    private val a = LatLon(-39.30, 175.50); private val b = LatLon(-39.30, 175.51)
    private val c = LatLon(-39.31, 175.51); private val d = LatLon(-39.31, 175.52)

    private fun features(json: String) = Json.parseToJsonElement(json).jsonObject["features"]!!.jsonArray.map { it.jsonObject }
        .filter { it["geometry"]!!.jsonObject["type"]!!.jsonPrimitive.content == "LineString" }
        .map { f -> f["properties"]!!.jsonObject.let { it["mode"]!!.jsonPrimitive.content to (it["closed"]?.jsonPrimitive?.content == "true") } to
            f["geometry"]!!.jsonObject["coordinates"]!!.jsonArray.size }

    @Test fun theOnlyPointIsMarkedAsTheStartUnlessThePlanEndsThere() {
        val none = emptyList<nz.bushline.shared.plan.Leg>()
        assertTrue("\"role\":\"start\"" in drawing.draw(none, listOf(a)))
        assertTrue("\"role\":\"via\"" in drawing.draw(none, listOf(a), arriving = true))
        assertTrue("\"role\":\"start\"" in drawing.draw(none, listOf(a)))
    }

    @Test fun aNetworkLegIsDrawnStrokeByStrokeAndOffTheLinesDashed() {
        val leg = NetworkLeg.of(a, d, followed = true, pieces = listOf(
            NetworkPiece(RunKind.OFF.code, 0, null, 50.0, listOf(a, b)),
            NetworkPiece(RunKind.FOOT_TRACK.code, 0, "T", 900.0, listOf(b, c)),
            NetworkPiece(RunKind.ROUTE.code, 0b100, null, 900.0, listOf(c, d)),
        ))
        val straight = Leg(LegMode.STRAIGHT, listOf(Pt.of(d), Pt.of(a)))
        val json = drawing.draw(listOf(leg, straight), listOf(a, d, a))
        assertEquals(listOf(("straight" to false) to 2, ("follow" to false) to 2, ("follow" to true) to 2, ("straight" to false) to 2), features(json))
    }

    @Test fun startAndFinishOnALoopUseOneTappableMarker() {
        fun labels(points: List<LatLon>) = Json.parseToJsonElement(drawing.draw(emptyList(), points))
            .jsonObject["features"]!!.jsonArray.map { it.jsonObject["properties"]!!.jsonObject["n"]!!.jsonPrimitive.content }
        assertEquals(listOf("1", "2", "3"), labels(listOf(a, b, c, a)))
        assertEquals(listOf("1", "2", "3", "4"), labels(listOf(a, b, c, d)))
    }

    @Test fun legsAreWrittenOutOnceWhileTheyAreTheSameLegs() {
        val legs = listOf(Leg(LegMode.FOLLOWS_LINE, listOf(Pt.of(a), Pt.of(b), Pt.of(c))))
        val first = drawing.draw(legs, listOf(a, c))
        assertSame(first, drawing.draw(legs, listOf(a, c)))
        assertEquals(listOf(("follow" to false) to 3), features(first))
    }
}
