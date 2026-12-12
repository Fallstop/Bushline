package nz.bushline.app.offline

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.offline.AreaGeometry
import org.junit.Assert.*
import org.junit.Test

class TripAreaTest {
    @Test fun aRouteQuoteCoversTheEntireLineAndHasTheSameMarginInBothAxes() {
        val line = listOf(LatLon(-42.0, 171.0), LatLon(-42.3, 171.4), LatLon(-42.0, 171.7))
        val draft = tripArea("Ridge route", BoundingBox.around(line)!!)!!
        assertEquals(setOf("topo", "osm"), draft.layers)
        assertTrue(line.all { AreaGeometry.contains(draft.ring!!, it) })
        val box = draft.trip!!
        assertEquals(500.0, Geodesy.distance(line.first(), LatLon(-42.0, box.west)), 10.0)
        assertEquals(500.0, Geodesy.distance(line.first(), LatLon(box.north, 171.0)), 10.0)
    }

    @Test fun theQuoteBelongsToTheChosenShapeAndTheRunsStaySeparate() {
        val segments = listOf(
            listOf(LatLon(-42.0, 171.0), LatLon(-42.3, 171.4)),
            listOf(LatLon(-42.0, 171.7)),
        )
        val box = tripArea("Valley", BoundingBox.around(segments.flatten())!!)!!
        val tight = box.around(segments) { points ->
            assertEquals(listOf(171.0, -42.0, 171.4, -42.3, Double.NaN, Double.NaN, 171.7, -42.0), points.toList())
            doubleArrayOf(170.99, -41.99, 171.71, -41.99, 171.4, -42.31)
        }
        val quote = QuoteUi(null, tight.layers!!, "Valley", null, null, tight.ring, requestedLayers = tight.layers)
        assertTrue(quote.matches(tight))
        val wider = tight.rectangleMode(true)
        assertEquals(box.ring, wider.ring)
        assertFalse(quote.matches(wider))
        assertEquals(tight, wider.rectangleMode(false))
        assertEquals(box, box.around(segments) { null })
    }

    @Test fun aPointGetsUsefulSurroundingsAndThePriceBelongsToTheCurrentSelection() {
        val draft = tripArea("Pass", BoundingBox(174.0, -39.0, 174.0, -39.0))!!
        assertEquals(2000.0, Geodesy.distance(draft.trip!!.center, LatLon(-39.0, draft.trip.east)), 25.0)
        val q = QuoteUi(null, draft.layers!!, "Pass", null, null, draft.ring, requestedLayers = draft.layers)
        assertTrue(q.matches(draft.copy(name = "New name")))
        assertFalse(q.matches(draft.copy(layers = draft.layers + "aerial")))
        assertFalse(q.matches(draft.copy(ring = null)))
        assertFalse(q.matches(null))
    }
}
