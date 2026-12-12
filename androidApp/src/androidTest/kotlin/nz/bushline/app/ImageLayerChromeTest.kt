package nz.bushline.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import nz.bushline.app.map.MapBridge
import nz.bushline.app.map.MapInsets
import nz.bushline.app.shell.*
import nz.bushline.app.theme.AlidadeTheme
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.UserLayer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImageLayerChromeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val camera = CameraReadout(LatLon(-41.0, 174.0), 13.0, 0.0, 9.5)
    private val corners = listOf(Pt(-41.0, 174.0), Pt(-41.0, 174.04), Pt(-41.04, 174.04), Pt(-41.04, 174.0))
    private val layer = UserLayer("i", "Trail map", UserLayer.Kind.IMAGE, corners = corners, file = "i.img", visible = false)
    private var saved: List<LatLon>? = null
    private var mapInsets = MapInsets()
    private var allowWrite = true

    @After fun clearProjection() {
        rule.runOnUiThread {
            MapBridge.project = null
            MapBridge.fromScreen = null
        }
    }

    private fun launch(route: Route) {
        rule.runOnUiThread {
            rule.activity.enableEdgeToEdge()
            // Fixed transform to verify gestures and keyboard behaviour independently of actual GPS and zoom.
            MapBridge.project = { coords, result ->
                for (i in 0..3) {
                    result[i * 2] = 200.0 + (coords[i * 2 + 1] - 174.0) * 8000
                    result[i * 2 + 1] = 450.0 - (coords[i * 2] + 41.0) * 8000
                }
            }
            MapBridge.fromScreen = { LatLon(-41.0 - (it.y - 450) / 8000.0, 174.0 + (it.x - 200) / 8000.0) }
        }
        rule.setContent {
            var state by remember { mutableStateOf(ShellState(camera = camera).open(Route.Library).open(Route.YourLayers).open(route)) }
            val yours = YoursActions(
                alignImage = { _, points, done -> if (allowWrite) saved = points; done(allowWrite) },
                pinImage = { _, _, points, done -> saved = points; done(true) },
            )
            val actions = ShellActions({ state = it(state) }, {}, {}, LiveActions(yours = yours))
            AlidadeTheme {
                BushlineLayout(state, actions, LiveUi(yours = LibraryFile(layers = listOf(layer)), doc = TEST_DOC)) { insets ->
                    SideEffect { mapInsets = insets }
                    Box(Modifier.fillMaxSize())
                }
            }
        }
    }

    @Test fun dragUndoTypedCoordinatesAndFailedSaveAllStayInTheEditor() {
        val fit = ImageAdjustment(layer)
        launch(Route.Align.Edit(fit))
        val handle = rule.onNodeWithTag("image-corner-0")
        handle.assertHasClickAction().assertIsDisplayed().performTouchInput {
            swipe(center, center + Offset(85f, 95f), 400)
        }
        rule.waitForIdle()
        assertTrue(fit.changed)
        assertTrue(fit.points.first().lon > 174.0)
        assertTrue(fit.points.first().lat < -41.0)
        assertNull(saved)
        rule.onNodeWithContentDescription("Undo corner move").performClick()
        rule.onNodeWithTag("save-corners").assertIsNotEnabled()
        assertFalse(fit.changed)
        handle.performClick()
        val field = rule.onNodeWithContentDescription("Corner coordinates")
        field.performTextReplacement("-41.05, 174.04")
        rule.onNodeWithText("Set corner").performClick()
        rule.onNodeWithText("That position would fold the image.").assertExists()
        field.performTextReplacement("-41.006, 174.002")
        rule.onNodeWithText("Set corner").performClick()
        allowWrite = false
        rule.onNodeWithTag("save-corners").performClick()
        rule.onNodeWithText("Can’t save the changes.", substring = true).assertExists()
        assertNull(saved)
        allowWrite = true
        rule.onNodeWithTag("save-corners").performClick()
        rule.onNodeWithText("Your layers").assertExists()
        assertEquals(listOf(LatLon(-41.006, 174.002)) + corners.drop(1).map { it.latLon }, saved)
    }

    @Test fun namingDoesNotMoveThePreviewOrChangeItsProjectedCorners() {
        val file = File.createTempFile("guide", ".png", rule.activity.cacheDir)
        try {
            val bmp = Bitmap.createBitmap(200, 320, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bmp.recycle()
            val route = Route.Align.New(Uri.fromFile(file).toString())
            launch(route)
            rule.waitUntil(5_000) { route.preview.value != null }
            rule.waitForIdle()
            val before = checkNotNull(route.preview.value)
            val insets = mapInsets
            rule.onNodeWithContentDescription("Name this layer").performClick().performTextInput("Hills")
            rule.waitForIdle()
            assertEquals(insets, mapInsets)
            assertEquals(before, route.preview.value)
            rule.onNodeWithText("Pin it here").assertIsDisplayed().performClick()
            rule.waitForIdle()
            val expected = listOf(before.topLeft, before.topRight, before.bottomRight, before.bottomLeft).map {
                checkNotNull(MapBridge.fromScreen).invoke(android.graphics.PointF(it.x, it.y))
            }
            assertEquals(expected, saved)
        } finally { file.delete() }
    }
}
