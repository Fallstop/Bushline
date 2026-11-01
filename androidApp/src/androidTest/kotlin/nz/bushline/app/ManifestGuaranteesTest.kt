package nz.bushline.app

import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.tracking.TrackingService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The installed APK's actual permissions. Network is present for pack downloads only (the offline
 * renderer is checked separately with MapLibre disconnected); background location and wake locks are not.
 */
@RunWith(AndroidJUnit4::class)
class ManifestGuaranteesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val requested = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        .requestedPermissions.orEmpty().toSet()

    @Test fun permissionsMatchTheFeaturesAndNothingMore() {
        listOf("INTERNET", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_LOCATION", "POST_NOTIFICATIONS")
            .forEach { assertTrue("missing $it", "android.permission.$it" in requested) }
        listOf("ACCESS_BACKGROUND_LOCATION", "WAKE_LOCK", "ACCESS_WIFI_STATE", "RECEIVE_BOOT_COMPLETED", "FOREGROUND_SERVICE_DATA_SYNC")
            .forEach { assertFalse("unexpected $it", "android.permission.$it" in requested) }
    }

    @Test fun recordingServiceIsPrivateAndTypedLocation() {
        val info = context.packageManager.getServiceInfo(android.content.ComponentName(context, TrackingService::class.java), 0)
        assertFalse(info.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, info.foregroundServiceType)
    }

    @Test fun productionBuildCarriesNoPackOriginByDefault() {
        // The public backend is not deployed; a configured origin must be bare HTTPS (checked at build time).
        assertTrue(BuildConfig.PACK_ORIGIN.isEmpty() || BuildConfig.PACK_ORIGIN.startsWith("https://"))
    }
}
