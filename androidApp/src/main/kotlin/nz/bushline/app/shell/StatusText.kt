package nz.bushline.app.shell

import nz.bushline.app.tileapi.NetStatus
import nz.bushline.app.topo.TopoDetail
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationSourceState
import nz.bushline.shared.tracking.FixRejection

enum class StatusAction(val label: String) {
    ShowNZ("Show NZ"), Wider("Wider map"), OfflineMaps("Offline maps"), Retry("Try again"), AllowLocation("Allow"), AllowPrecise("Allow precise"),
    LocationSettings("Turn on"), AppSettings("Settings"), InternetSettings("Internet settings"),
}

/**
 * One plain sentence about why the map or your position is not what you might expect, and what to do.
 * [speech] is what TalkBack announces when the line changes; it leaves out figures that tick, such as a fix's age.
 */
data class StatusLine(val text: String, val action: StatusAction? = null, val alert: Boolean = false, val speech: String = text)

/** The first-run explanation of limited map detail. [busy] while a check is running. */
data class NoMapText(val title: String, val body: String, val action: StatusAction?, val busy: Boolean = false)

object StatusText {
    const val SLOW_FIX_SECONDS = 20L

    /**
     * Position problems come first, but only once the user has asked to see where they are. Network lines
     * appear only over a map that exists; with no map at all, [noMap] says it instead.
     */
    fun line(locate: Boolean, live: LiveUi, hasMap: Boolean, slowFix: Boolean, detail: TopoDetail = TopoDetail.Normal, map: String = "Topo"): StatusLine? =
        (if (locate) location(live, slowFix) else null) ?: if (hasMap) coverage(detail, map, live.net.online) ?: network(live) else null

    private fun coverage(detail: TopoDetail, map: String, online: Boolean): StatusLine? = when (detail) {
        TopoDetail.Normal -> null
        TopoDetail.Reduced -> StatusLine(if (online) "Reduced $map detail" else "Offline · Reduced $map detail")
        else -> {
            val missing = if (detail == TopoDetail.Partial) "Some $map missing" else "No $map detail here"
            if (online) StatusLine(missing, StatusAction.Retry, alert = true)
            else StatusLine("Offline · $missing", StatusAction.Wider)
        }
    }

    /** Cross the Topo50 / Topo250 boundary in one tap. Keep the same centre, route and sheet. */
    fun widerZoom(zoom: Double) = when {
        zoom >= 11.1 -> 10.7
        zoom >= 8.8 -> 8.3
        else -> 5.0
    }

    /** Keep the overview and any user geometry visible. Do not put a card across the map. */
    fun overview(live: LiveUi, zoom: Double?): StatusLine? {
        if (!live.overviewOnly) return null
        val info = noMap(live.hasServer, live.net)
        if (info.busy) return StatusLine("Loading map details…")
        if (zoom != null && zoom >= nz.bushline.app.tileapi.CountryOverview.HIDE_AT)
            return StatusLine("No detail at this scale", StatusAction.ShowNZ)
        val label = if (info.action == StatusAction.InternetSettings) "Offline · overview only" else info.title
        return StatusLine(label, info.action, speech = label + ". " + info.body)
    }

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
            !live.isFresh(fix) -> StatusLine("Your last position is ${LiveText.age(live, fix)} old. Waiting for a new one.", alert = true,
                speech = "Your last position is out of date. Waiting for a new one.")
            else -> null
        }
    }

    fun noMap(hasServer: Boolean, net: NetStatus): NoMapText = when {
        !hasServer -> NoMapText("Overview only", "This build includes the New Zealand overview. No server is configured for detailed maps.", null)
        net.checking -> NoMapText("Loading map details", "You can browse the New Zealand overview while the map loads.", null, busy = true)
        !net.online -> NoMapText("You're offline",
            "The New Zealand overview works offline. Connect to load detailed maps and save an area.", StatusAction.InternetSettings)
        net.serverDown -> NoMapText("Can't reach the map server",
            "Try again in a few minutes. Your saved routes, places and walks are still on this phone.",
            StatusAction.Retry)
        net.unreadable -> NoMapText("Couldn't store the map",
            "Free up space on this phone or update Bushline, then try again.",
            StatusAction.Retry)
        else -> NoMapText("Overview only",
            "Connect to load detailed maps. The New Zealand overview is included.", StatusAction.Retry)
    }
}
