package nz.bushline.app.shell

import nz.bushline.app.tileapi.NetStatus
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.shared.tracking.FixRejection

enum class StatusAction(val label: String) {
    OfflineMaps("Offline maps"), Retry("Try again"), AllowLocation("Allow"), AllowPrecise("Allow precise"),
    LocationSettings("Turn on"), AppSettings("Settings"), InternetSettings("Internet settings"),
}

/**
 * One plain sentence about why the map or your position is not what you might expect, and what to do.
 * [speech] is what TalkBack announces when the line changes; it leaves out figures that tick, such as a fix's age.
 */
data class StatusLine(val text: String, val action: StatusAction? = null, val alert: Boolean = false, val speech: String = text)

/** The card shown over a map that has nothing to draw yet. [busy] while a check is running. */
data class NoMapText(val title: String, val body: String, val action: StatusAction?, val busy: Boolean = false)

object StatusText {
    const val SLOW_FIX_SECONDS = 20L

    /**
     * Position problems come first, but only once the user has asked to see where they are. Network lines
     * appear only over a map that exists; with no map at all, [noMap] says it instead.
     */
    fun line(locate: Boolean, live: LiveUi, hasMap: Boolean, slowFix: Boolean): StatusLine? =
        (if (locate) location(live, slowFix) else null) ?: if (hasMap) network(live) else null

    fun network(live: LiveUi): StatusLine? = when {
        !live.net.online -> StatusLine(
            if (live.doc != null) "Offline · downloaded areas and DOC data still work" else "Offline · downloaded areas still work",
            StatusAction.OfflineMaps, speech = if (live.doc != null) "Offline. Downloaded areas and DOC data still work." else "Offline. Downloaded areas still work.")
        live.net.serverDown -> StatusLine("Can't reach Bushline's map server. The signal may be weak or the server busy. Downloaded areas still work.",
            StatusAction.Retry, alert = true)
        else -> null
    }

    fun location(live: LiveUi, slowFix: Boolean): StatusLine? {
        val loc = live.location
        val fix = loc.fix
        return when {
            loc.access == LocationAccess.NONE -> StatusLine("Bushline isn't allowed to use location.",
                if (live.locationBlocked) StatusAction.AppSettings else StatusAction.AllowLocation, alert = true)
            loc.access == LocationAccess.APPROXIMATE -> StatusLine("Bushline has approximate location only, so it can't show where you are.",
                if (live.locationBlocked) StatusAction.AppSettings else StatusAction.AllowPrecise, alert = true)
            loc.source == LocationSourceState.PROVIDER_DISABLED -> StatusLine("Location is turned off on this phone.", StatusAction.LocationSettings, alert = true)
            loc.source == LocationSourceState.HARDWARE_UNAVAILABLE || loc.source == LocationSourceState.ERROR || loc.clockUnavailable ->
                StatusLine(LiveText.position(live).description + ".", alert = true)
            // Other rejections (an old or inconsistent fix) are diagnostics; to the user it is still looking.
            fix == null && loc.rejection == FixRejection.MOCK -> StatusLine("Ignoring positions from a mock location app.", alert = true)
            fix == null -> StatusLine(if (slowFix) "Still looking for GPS. It needs open sky; bush, gorges and buildings slow it down." else "Finding your position…")
            !live.isFresh(fix) -> StatusLine("Your last position is ${LiveText.age(live, fix)} old. Waiting for a new fix.", alert = true,
                speech = "Your last position is out of date. Waiting for a new fix.")
            else -> null
        }
    }

    fun noMap(hasServer: Boolean, net: NetStatus): NoMapText = when {
        !hasServer -> NoMapText("No map on this phone yet", "This build has no map server configured, and no map was saved earlier.", null)
        net.checking -> NoMapText("Getting the map", "Bushline is fetching its map of New Zealand.", null, busy = true)
        !net.online -> NoMapText("You're offline",
            "Bushline needs a connection to fetch its map of New Zealand. Connect to Wi-Fi or mobile data and it appears by itself; " +
                "then download areas for where you'll be without signal. Your routes, places and walks are safe.", StatusAction.InternetSettings)
        net.serverDown -> NoMapText("Can't reach the map server",
            "Bushline couldn't reach its map server. The signal may be weak, or the server busy. Try again in a few minutes. " +
                "Your routes, places and walks are safe.",
            StatusAction.Retry)
        net.unreadable -> NoMapText("Couldn't store the map",
            "Bushline reached its server but couldn't store or read the map. Free up some space on the phone, or update Bushline, then try again.",
            StatusAction.Retry)
        else -> NoMapText("No map on this phone yet",
            "Bushline fetches its map of New Zealand when it is online. Your routes, places and walks are safe.", StatusAction.Retry)
    }
}
