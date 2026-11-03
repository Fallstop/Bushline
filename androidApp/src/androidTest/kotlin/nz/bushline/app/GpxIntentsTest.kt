package nz.bushline.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.gpx.GpxInbox
import nz.bushline.app.gpx.GpxReceiverActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the installed manifest actually offers to other apps' "Open with" and "Share". */
@RunWith(AndroidJUnit4::class)
class GpxIntentsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val receiver = ComponentName(context, GpxReceiverActivity::class.java)
    private val doc = Uri.parse("content://com.example.files/document/42")

    private fun resolves(i: Intent) = context.packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
        .any { it.activityInfo.packageName == receiver.packageName && it.activityInfo.name == receiver.className }

    @Test fun gpxAndTheGenericTypesAppsUseOpenAndShareIntoBushline() {
        for (type in listOf("application/gpx+xml", "application/x-gpx+xml", "application/gpx", "application/xml", "text/xml", "application/octet-stream")) {
            assertTrue("VIEW $type", resolves(Intent(Intent.ACTION_VIEW).setDataAndType(doc, type)))
            assertTrue("SEND $type", resolves(Intent(Intent.ACTION_SEND).setType(type)))
            assertTrue("SEND_MULTIPLE $type", resolves(Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)))
        }
    }

    @Test fun aVagueTypeOpensOnlyWhenThePathSaysGpx() {
        assertTrue(resolves(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/external/file/Routeburn.day.1.gpx"), "application/x-unknown")))
        assertFalse(resolves(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/external/file/photo.jpg"), "application/x-unknown")))
    }

    @Test fun unrelatedFilesAndTextDoNotOfferBushline() {
        for (type in listOf("text/plain", "image/jpeg", "application/pdf")) {
            assertFalse("VIEW $type", resolves(Intent(Intent.ACTION_VIEW).setDataAndType(doc, type)))
            assertFalse("SEND $type", resolves(Intent(Intent.ACTION_SEND).setType(type)))
        }
    }

    @Test fun onlyTheReceiverIsExportedForImportsAndUnknownSessionsAreIgnored() {
        val info = context.packageManager.getActivityInfo(receiver, 0)
        assertTrue(info.exported)
        val forged = Intent(GpxInbox.ACTION_OPEN).putExtra(GpxInbox.EXTRA_ID, "not-a-session")
        assertNull(GpxInbox.idFrom(forged))
        val id = GpxInbox.begin()
        assertEquals(id, GpxInbox.idFrom(Intent(GpxInbox.ACTION_OPEN).putExtra(GpxInbox.EXTRA_ID, id)))
        GpxInbox.discard(id)
    }
}
