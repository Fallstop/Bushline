package nz.bushline.app.panels

import org.junit.Assert.assertEquals
import org.junit.Test

class FacilityListTest {
    @Test fun aGeneralFacilityGivesWayToAnExactOne() {
        assertEquals(listOf("Cooking", "Toilets – non-flush", "Water from tap – not treated, boil before use"),
            facilityList(listOf("Cooking", "Toilets - non-flush", "Water from tap - not treated, boil before use", "Water supply")))
        assertEquals(listOf("Toilets – flush"), facilityList(listOf("Toilets", "Toilets - flush")))
    }

    @Test fun twoExactOnesAreBothKept() {
        assertEquals(listOf("Water from stream", "Water from tap – treated, suitable for drinking"),
            facilityList(listOf("Water from stream", "Water from tap - treated, suitable for drinking", "Water supply")))
        assertEquals(listOf("Shower – cold", "Shower – hot"), facilityList(listOf("Shower - cold", "Shower - hot")))
    }

    @Test fun aGeneralOneAloneStays() {
        assertEquals(listOf("Water supply", "Mattresses"), facilityList(listOf("Water supply", "Mattresses", "Mattresses")))
    }
}
