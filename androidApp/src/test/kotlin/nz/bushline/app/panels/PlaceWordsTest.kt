package nz.bushline.app.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceWordsTest {
    @Test fun muellerHutsFacilitiesInPlainWords() {
        assertEquals(listOf("Cooking", "Mattresses", "Lighting", "Toilet", "Tap water, boil before drinking"),
            PlaceWords.facilities(listOf("Cooking", "Mattresses", "Lighting", "Toilets - non-flush",
                "Water from tap - not treated, boil before use", "Water supply")))
    }

    @Test fun aGeneralLabelGivesWayToASpecificOne() {
        assertEquals(listOf("Flush toilet"), PlaceWords.facilities(listOf("Toilets", "Toilets - flush")))
        assertEquals(listOf("Stream water", "Drinking water on tap"),
            PlaceWords.facilities(listOf("Water supply", "Water from stream", "Water from tap - treated, suitable for drinking")))
    }

    @Test fun aGeneralLabelAloneIsSaidPlainly() {
        assertEquals(listOf("Water", "Toilet"), PlaceWords.facilities(listOf("Water supply", "Toilets")))
    }

    @Test fun twoLabelsThatSayTheSameAreShownOnce() {
        assertEquals(listOf("Toilet"), PlaceWords.facilities(listOf("Toilets - non-flush", "Toilets")))
    }

    @Test fun everyLabelInTheTableIsPlainAndHasNoDash() {
        PlaceWords.FACILITIES.values.forEach { assert(" - " !in it && '–' !in it && '—' !in it) { it } }
        assertEquals("Fire pit", PlaceWords.facilities(listOf("Fire pit/place for campfires (except in fire bans)")).single())
        assertEquals("Wheelchair access with help", PlaceWords.facilities(listOf("Wheelchair accessible with assistance")).single())
    }

    @Test fun anUnknownLabelIsShownAsDocWroteIt() {
        assertEquals(listOf("Wheelchair access (assistance)"), PlaceWords.facilities(listOf("Wheelchair access (assistance)")))
    }

    @Test fun kindsReadAsWords() {
        assertEquals("Serviced alpine hut", PlaceWords.kind("Serviced Alpine", campsite = false))
        assertEquals("Serviced alpine hut", PlaceWords.kind("Serviced-Alpine Hut", campsite = false))
        assertEquals("Basic hut or bivvy", PlaceWords.kind("Basic/bivvies", campsite = false))
        assertEquals("Basic hut or bivvy", PlaceWords.kind("Basic/Bivvy Hut", campsite = false))
        assertEquals("Great Walk hut", PlaceWords.kind("Great Walk Hut", campsite = false))
        assertEquals("Great Walk campsite", PlaceWords.kind("Great walk", campsite = true))
        assertEquals("Standard campsite", PlaceWords.kind("Standard", campsite = true))
        assertEquals("Serviced campsite", PlaceWords.kind("Services", campsite = true))
        assertEquals("DOC hut", PlaceWords.kind(null, campsite = false))
    }

    @Test fun bookingIsASentence() {
        assertEquals("bookings required", PlaceWords.booking("Required"))
        assertEquals("first come, first served", PlaceWords.booking("First come"))
        assertNull(PlaceWords.booking(null))
    }
}

class AltitudeTest {
    @Test fun highPlacesToTenMetresLowOnesToTheMetre() {
        assertEquals(1810.0, altitude(1806.4), 0.0)
        assertEquals(100.0, altitude(99.6), 0.0)
        assertEquals(4.0, altitude(3.7), 0.0)
    }
}
