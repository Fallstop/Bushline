package nz.bushline.app.tileapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPartsTest {
    private val told = ArrayList<String>()
    private fun parts(start: String?) = NetworkParts<String, String>(start) { network, can, blocked -> told += "$network $can${if (blocked) " blocked" else ""}" }
    private fun said() = told.toList().also { told.clear() }

    /** As Android 16 calls back in a process that another app has just started. */
    @Test fun aNetworkIsNotOpenBeforeAndroidSaysSo() {
        val parts = parts(null)
        parts.available("wifi")
        parts.capabilities("wifi", "validated")
        assertEquals("whether it is blocked comes last", emptyList<String>(), said())
        parts.blocked("wifi", true)
        assertEquals(listOf("wifi validated blocked"), said())
        parts.blocked("wifi", false)
        assertEquals(listOf("wifi validated"), said())
    }

    @Test fun oneThatWasActiveAtTheStartIsOpen() {
        val parts = parts("wifi")
        parts.available("wifi")
        parts.capabilities("wifi", "validated")
        parts.blocked("wifi", false)
        assertEquals(listOf("wifi validated"), said())
    }

    @Test fun anotherNetworkIsNotTakenForTheLast() {
        val parts = parts("wifi")
        parts.capabilities("wifi", "validated")
        parts.available("mobile")
        parts.capabilities("wifi", "weak")
        assertFalse(parts.lost("wifi"))
        parts.capabilities("mobile", "metered")
        assertEquals(listOf("wifi validated"), said())
        parts.blocked("mobile", false)
        assertEquals(listOf("mobile metered"), said())
        assertTrue(parts.lost("mobile"))
        parts.blocked("mobile", true)
        assertEquals(emptyList<String>(), said())
    }
}
