package nz.bushline.app.update

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import nz.bushline.app.tileapi.NetStatus

/** The app store that this build is for updates it. */
@Suppress("UNUSED_PARAMETER")
fun appUpdates(app: Context, scope: CoroutineScope, net: Flow<NetStatus>, walking: () -> Boolean): AppUpdates? = null
