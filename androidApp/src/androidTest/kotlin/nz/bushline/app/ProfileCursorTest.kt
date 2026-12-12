package nz.bushline.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.map.ProfileMarker
import nz.bushline.app.shell.MapCommand
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ProfileCursorTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun onlyAHiddenSettledMarkerReframesAndKeepsScaleAndBearing() {
        val map = ImageryProbe.settledMap(rule, rule.activity)
        val start = LatLon(-41.28, 174.78)
        val end = LatLon(-41.19, 174.89)
        val stop = LatLon(-41.22, 174.81)
        fun view(): CameraPosition {
            lateinit var at: CameraPosition
            ImageryProbe.onMain { at = map.cameraPosition }
            return at
        }
        val original = view()
        fun near(p: LatLon) = view().target!!.let { abs(it.longitude - p.lon) + abs(it.latitude - p.lat) < 0.00005 }
        fun settle() {
            rule.mainClock.advanceTimeBy(650)
            android.os.SystemClock.sleep(550)
            rule.waitForIdle()
        }
        try {
            ImageryProbe.onMain {
                map.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(original)
                    .target(LatLng(start.lat, start.lon)).zoom(14.25).bearing(21.0).build()))
            }
            rule.waitUntil(3000) { near(start) }
            ProfileMarker.select(end, reveal = false) // Active walk.
            settle()
            assertTrue(near(start))
            ProfileMarker.select(start.copy(lat = start.lat + .0001))
            settle()
            assertTrue(near(start))
            ProfileMarker.select(end)
            rule.waitUntil(5000) { near(end) }
            assertEquals(14.25, view().zoom, .0001)
            assertEquals(21.0, view().bearing, .001)
            ProfileMarker.select(start)
            rule.mainClock.advanceTimeBy(40)
            ImageryProbe.onMain {
                ViewModelProvider(rule.activity)[ShellViewModel::class.java].command(MapCommand.CenterOn(stop.lat, stop.lon))
            }
            rule.waitUntil(5000) { near(stop) }
            settle()
            assertTrue("old profile point took back the camera", near(stop))
        } finally {
            ProfileMarker.clear()
            ImageryProbe.onMain { map.moveCamera(CameraUpdateFactory.newCameraPosition(original)) }
        }
    }
}
