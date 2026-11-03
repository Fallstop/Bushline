package nz.bushline.app

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** An upgrade from a build with the Anchorage demo pack leaves nothing of it behind. */
@RunWith(AndroidJUnit4::class)
class RetiredPackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun upgradeRemovesThePackStoreFixtureImageryAndSourceChoice() {
        val left = listOf(
            File(context.noBackupFilesDir, "pack-store/objects/" + "a".repeat(64)),
            File(context.filesDir, "packs/nz-abel-anchorage/vector.pmtiles"),
            File(context.filesDir, "imagery/" + "b".repeat(64) + ".pmtiles"),
        )
        left.forEach { it.parentFile!!.mkdirs(); it.writeText("old") }
        val prefs = context.getSharedPreferences("map", Context.MODE_PRIVATE)
        // These are the app's real preferences (clean() reads that file), so a device's own camera is put back.
        val camera = prefs.getString("camera", null)
        prefs.edit(commit = true) { putString("source", "downloaded:anchorage"); putString("camera", "-40.9,173.0,13.0,0.0") }
        val areas = File(context.noBackupFilesDir, "tile-api").apply { mkdirs() }
        try { check(prefs, areas) } finally {
            prefs.edit(commit = true) { if (camera == null) remove("camera") else putString("camera", camera) }
        }
    }

    private fun check(prefs: android.content.SharedPreferences, areas: File) {
        RetiredPack.clean(context)

        assertFalse(File(context.noBackupFilesDir, "pack-store").exists())
        assertFalse(File(context.filesDir, "packs").exists())
        assertFalse(File(context.filesDir, "imagery").exists())
        assertFalse(prefs.contains("source"))
        assertEquals("the saved camera is the user's, not the pack's", "-40.9,173.0,13.0,0.0", prefs.getString("camera", null))
        assertTrue("offline areas and release metadata are untouched", areas.isDirectory)
        RetiredPack.clean(context)
    }
}
