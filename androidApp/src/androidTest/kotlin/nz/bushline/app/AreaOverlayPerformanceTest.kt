package nz.bushline.app

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.map.AreaFeatures
import nz.bushline.app.map.AreaLook
import nz.bushline.app.map.AreaShape
import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.offline.Piece
import nz.bushline.shared.tileapi.Point
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import kotlin.system.measureNanoTime

/** One progress update with the offline sheet visible. No live transfers, GPU or location reads. */
@RunWith(AndroidJUnit4::class)
class AreaOverlayPerformanceTest {
    @Test fun downloadOverlayAndLayerTotals() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bushlineAreaPerformance") == "true")
        // ART reports allocations for the whole process. Allow startup work
        // (notably the DOC index) to settle before both sets of measurements.
        android.os.SystemClock.sleep(3000)
        fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull() ?: 0
        fun box(x: Int, y: Int, size: Int) = listOf(
            Point(174.0 + x * .001, -41.0 + y * .001), Point(174.0 + (x + size) * .001, -41.0 + y * .001),
            Point(174.0 + (x + size) * .001, -41.0 + (y + size) * .001), Point(174.0 + x * .001, -41.0 + (y + size) * .001),
        )
        for (side in listOf(16, 32)) {
            val ring = box(0, 0, side)
            val pieces = listOf("topo", "aerial").flatMap { layer ->
                List(side * side) { n ->
                    Piece("$layer-$n", layer, "$layer/1", 4096, listOf(box(n % side, n / side, 1)))
                }
            }
            // One layer and half of the next are saved. Each update has a fresh snapshot.
            val count = pieces.size * 3 / 4
            val done = pieces.take(count).associate { it.key to it.bytes }
            var expected: Int? = null
            repeat(9) { run ->
                val fill = AreaFill(pieces, done)
                val area = AreaShape("route", "Test map", ring, AreaLook.Running, fill)
                val bytes = allocated()
                val geo: String
                val duration = measureNanoTime {
                    geo = AreaFeatures.build(listOf(area), grid = false)
                    assertEquals(4096L * count, fill.layers.sumOf { it.done })
                }
                val allocatedBytes = allocated() - bytes
                val hash = geo.hashCode()
                expected?.let { assertEquals(it, hash) }
                expected = hash
                Log.i("BushlineArea", "pieces=${pieces.size} run=$run us=${duration / 1000} " +
                    "allocated=$allocatedBytes chars=${geo.length} hash=$hash")
                if (run == 8) {
                    val sha = MessageDigest.getInstance("SHA-256").digest(geo.encodeToByteArray()).toHexString()
                    Log.i("BushlineArea", "geojson ${pieces.size} sha256=$sha")
                }
            }
        }
    }
}
