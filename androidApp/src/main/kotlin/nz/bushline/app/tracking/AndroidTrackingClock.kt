package nz.bushline.app.tracking

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.TrackingClock

class AndroidTrackingClock(private val bootId: String) : TrackingClock {
    init { require(bootId.isNotBlank()) }
    override fun now() = ClockReading(bootId, SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis())
    companion object {
        fun from(context: Context): AndroidTrackingClock {
            val count = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            check(count >= 0) { "A stable device boot identifier is required" }
            return AndroidTrackingClock("android-boot-$count")
        }
    }
}
