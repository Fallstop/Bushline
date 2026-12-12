package nz.bushline.app.library

import java.io.ByteArrayOutputStream
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LegRun
import nz.bushline.shared.plan.Pt
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class RouteGeometryTest {
    @Test fun allDoublesTimestampsBreaksAndSurfaceMetadataRoundTripExactly() {
        val rng = Random(2026)
        val input = listOf(0, 1, 2, 1023, 1024, 1025, 4099).map { n ->
            val points = List(n) { i -> when (i % 8) {
                0 -> Pt(-0.0, 179.99999999999997, -0.0, Long.MIN_VALUE)
                1 -> Pt(-89.99999999999999, -180.0, 1e-20, Long.MAX_VALUE)
                2 -> Pt(90.0, 180.0, null, 0)
                3 -> Pt(-41.0, 173.0, 1000.0, null)
                4 -> Pt(-41.0, 173.0000001, null, null)
                5 -> Pt(-41.0 - i / 1e7, 172.1234567, 20.123, -i.toLong())
                else -> Pt(rng.nextDouble(-50.0, -34.0), rng.nextDouble(166.0, 179.0), rng.nextDouble(-500.0, 4000.0), rng.nextLong())
            } }
            Leg(LegMode.FOLLOWS_LINE, points, listOf("doc:12#0"), listOf(LegRun(0, 1, 238.4, "Waiōhine", 3, true)))
        }
        val bytes = ByteArrayOutputStream().also { RouteGeometry.write(input, it) }.toByteArray()
        assertEquals(input, RouteGeometry.read(bytes.inputStream()))
        for (end in listOf(0, 4, 16, bytes.size / 2, bytes.size - 1)) {
            assertThrows(Exception::class.java) { RouteGeometry.read(bytes.inputStream(0, end)) }
        }
    }
}
