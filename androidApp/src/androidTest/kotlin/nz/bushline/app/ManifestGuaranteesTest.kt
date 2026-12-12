package nz.bushline.app

import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import nz.bushline.app.tracking.TrackingService
import nz.bushline.app.tileapi.ApiOrigin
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

    @Test fun onlyDebugCanConfigureTheLoopbackApiOrigin() {
        val policy = NetworkSecurityPolicy.getInstance()
        assertFalse(policy.isCleartextTrafficPermitted("tiles.example"))
        // Both instrumented hosts serve TileApiFixture locally. The benchmark resource
        // overlay is only present for -Pbushline.testBuildType=benchmark.
        assertTrue(policy.isCleartextTrafficPermitted("127.0.0.1"))
        assertFalse(policy.isCleartextTrafficPermitted("127.0.0.2"))
        val origin = BuildConfig.API_ORIGIN
        if (origin.isNotEmpty()) {
            assertTrue(origin.startsWith("https://") || (BuildConfig.DEBUG && origin == "http://127.0.0.1:8088"))
            assertEquals(origin, ApiOrigin.validate(origin, BuildConfig.DEBUG))
        }
    }
}
