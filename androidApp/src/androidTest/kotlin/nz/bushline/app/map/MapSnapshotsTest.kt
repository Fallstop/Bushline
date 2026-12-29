package nz.bushline.app.map

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import nz.bushline.app.shell.Basemap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MapSnapshotsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val centre = LatLng(-41.29, 174.78)
    private val camera = CameraPosition.Builder().target(centre).zoom(13.0).build()
    private val region = LatLngBounds.from(-41.28, 174.79, -41.30, 174.77)

    private fun style(colour: String) = """{"version":8,"sources":{},"layers":[
        {"id":"paper","type":"background","paint":{"background-color":"$colour"}}]}"""

    @Test fun interruptedLayerCannotPaintTheNextLayerOrArea() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            try {
                repeat(8) { i ->
                    // Start a real frame, then leave the page before the callback.
                    val left = launch(start = CoroutineStart.UNDISPATCHED) {
                        MapSnapshots.draw(context, 112, 72, 1f, style("#a32a21"), camera = camera)
                    }
                    left.cancel()
                    if (i == 3) MapSnapshots.trim()
                    val area = i % 2 == 0
                    val colour = if (area) "#2164cd" else "#227853"
                    val width = if (area) 64 else 112
                    val shot = checkNotNull(MapSnapshots.draw(
                        context, width, 64, 1f, style(colour),
                        region = region.takeIf { area }, camera = camera.takeUnless { area },
                    ))
                    left.join()
                    val bitmap = shot.bitmap
                    assertEquals(width, bitmap.width)
                    assertEquals(64, bitmap.height)
                    val point = shot.pixelForLatLng(centre)
                    assertTrue(abs(point.x - width / 2f) < 1 && abs(point.y - 32f) < 1)
                    assertEquals(Color.parseColor(colour), bitmap.getPixel(width / 2, 32))
                }
            } finally {
                MapSnapshots.trim()
            }
        }
    }

    /** A map is drawn again for each tile and font that comes. The last of those frames can end after the picture was taken. */
    @Test fun aPictureIsNeverTheOneAskedForBefore(): Unit = runBlocking {
        val template = context.assets.open(AlidadeStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() }
        val overview = previewStyle(AlidadeStyle.build(template, null, "https://bushline.invalid"), Basemap.Vector, relief = false)
        val sea = "#a9cfe1"
        val colours = listOf(sea, "#227853")
        val wrong = withContext(Dispatchers.Main.immediate) {
            // A page that moves keeps the main thread awake, so it takes the picture as soon as there is one.
            val page = launch { while (true) yield() }
            try {
                (0 until 300).filter { i ->
                    val at = CameraPosition.Builder().target(LatLng(-44.0 + i % 11 * .5, 171.0 + i % 7 * .5)).zoom(5.2).build()
                    val shot = checkNotNull(MapSnapshots.draw(context, 119, 71, 2.6f, overview.replace(sea, colours[i % 2]), camera = at))
                    val b = shot.bitmap
                    (0 until b.width step 4).any { x -> (0 until b.height step 4).any { y -> b.getPixel(x, y) == Color.parseColor(colours[1 - i % 2]) } }
                }
            } finally {
                page.cancel()
                MapSnapshots.trim()
            }
        }
        assertEquals(emptyList<Int>(), wrong)
    }
}
