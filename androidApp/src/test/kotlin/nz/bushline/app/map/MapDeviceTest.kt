package nz.bushline.app.map

import org.junit.Assert.assertEquals
import org.junit.Test

class MapDeviceTest {
    private var now = 0L
    private val device = MapDevice { now }

    private fun lose() = device.heard("Mbgl-MapRenderer", "vk::Queue::submit: ErrorDeviceLost")

    @Test fun aLostDeviceAsksForOneNewMapHoweverOftenTheOldOneSaysSo() {
        lose()
        repeat(100) { now += 16; lose() }
        assertEquals(1, device.generation.value)
    }

    @Test fun theNewMapMayLoseItsDeviceToo() {
        lose()
        now += 5_000
        lose()
        assertEquals(2, device.generation.value)
    }

    @Test fun otherErrorsLeaveTheMapAlone() {
        device.heard("Mbgl-MapRenderer", "vk::Queue::presentKHR: ErrorOutOfDateKHR")
        device.heard("Mbgl-HttpRequest", "ErrorDeviceLost")
        device.heard("Mbgl-MapRenderer", null)
        assertEquals(0, device.generation.value)
    }
}
