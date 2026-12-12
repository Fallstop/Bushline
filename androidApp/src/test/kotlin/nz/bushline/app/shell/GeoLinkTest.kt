package nz.bushline.app.shell

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Exchange
import org.junit.Assert.*
import org.junit.Test

class GeoLinkTest {
    @Test fun receiveNamesWithUnicodeCoordinatesAndDocLinksWithoutLoadingTheirOrigin() {
        val at = LatLon(-43.811953, -176.487561)
        val name = "Te Pūkeko & pā + 2 / #1?"
        val pin = GeoLink.Pin(at, name)
        val location = "https://map.example/#map=14/-43.811953/-176.487561"
        assertEquals(pin, GeoLink.receive("$location&pin=1&label=Te+P%C5%ABkeko+%26+p%C4%81+%2B+2+%2F+%231%3F%0A%E2%80%AE"))
        assertEquals(pin, GeoLink.receive(Exchange.placeText(name, at)))
        assertEquals(GeoLink.Pin(at, null), GeoLink.receive("-43.811953, -176.487561"))
        assertEquals(GeoLink.Doc("doc-walk:01e52", at), GeoLink.parse("$location&doc=doc-walk%3A01e52"))
        assertEquals(GeoLink.Doc("doc:ABTASCOT-HS01-HT01", null), GeoLink.parse("https://any.example/?doc=doc%3AABTASCOT-HS01-HT01"))
        assertEquals(GeoLink.Pin(LatLon(-41.23, 174.87), null), GeoLink.receive("https://maps.google.com/?q=-41.23%2C174.87"))
    }

    @Test fun receivedUrlsAreDataOnlyAndMalformedFragmentsDoNotFallBackToTheirCamera() {
        for (bad in listOf("content://maps/doc", "file:///data/?q=-44,174", "https://user@map.test/#map=14/-41/174&pin=1",
            "https://example.test/#map=14/-41/174&doc=../bad", "https://map.test/#map=25/-41/174&pin=1",
            "https://map.test/#map=15/175/-41&pin=1", "https://map.test/#map=13/-43/211&pin=1",
            "https://example.test/#map=14/-41/174&pin=1&label=%XX", "geo:0,0?q=%", "name of a place",
            "https://example.invalid/path", "South Island" + "1".repeat(9000))) assertNull(bad.take(50), GeoLink.receive(bad))
    }

    @Test fun acceptsUrisWithCoordinatesLabelsOrPlaceNames() {
        val p = LatLon(-43.94, -176.55)
        assertEquals(GeoLink.Pin(p, null), GeoLink.parse("geo:-43.94,-176.55?z=13"))
        assertEquals(GeoLink.Pin(p, "My place"), GeoLink.parse("geo:0,0?z=13&q=-43.94%2C-176.55%28My+place%29"))
        assertEquals(GeoLink.Search("Lake Taupō"), GeoLink.parse("geo:0,0?q=Lake%20Taup%C5%8D"))
    }

    @Test fun noPlaceholderNonGeoOrMalformedLink() {
        for (bad in listOf("geo:0,0", "geo:96,275", "https://example.com/?q=NZ", "geo:0,0?q=%", "geo:0,0?q=01,490", "geo:" + "1".repeat(2048))) {
            assertNull(bad.take(50), GeoLink.parse(bad))
        }
    }

    @Test fun openingALinkDoesNotLoseAPendingDraft() {
        val started = ShellState().startPlan(PlanDraft().put(LatLon(-40.0, 174.8)))
        val incoming = started.open(Route.Pin(LatLon(-41.0, 175.0), label = "Incoming"))
        assertEquals(started.plan, incoming.back().plan)
        assertEquals(Route.Plan, incoming.back().route)
    }
}
