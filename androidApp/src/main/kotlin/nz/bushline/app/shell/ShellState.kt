package nz.bushline.app.shell

import nz.bushline.app.tracking.SectionDraft
import nz.bushline.shared.geo.LatLon

enum class Tab(val label: String) { Map("Map"), Packs("Packs"), Routes("Routes"), Sky("Sky") }

/** Plate heights: Peek shows a one-glance summary, Half adds details, Full is for reading. */
enum class Detent { Peek, Half, Full }

enum class Basemap(val label: String) { Topo("Topo50"), Vector("OSM vector"), Aerial("Aerial") }

data class Overlays(val docTracks: Boolean = true, val huts: Boolean = true, val coverage: Boolean = true)

/** What the map camera reports; metersPerPixel is per physical pixel at the camera target. */
data class CameraReadout(val target: LatLon, val zoom: Double, val bearing: Double, val metersPerPixel: Double)

data class ShellState(
    val tab: Tab = Tab.Map,
    val detent: Detent = Detent.Peek,
    val basemap: Basemap = Basemap.Topo,
    val overlays: Overlays = Overlays(),
    val layersOpen: Boolean = false,
    val creditsOpen: Boolean = false,
    val selectedTrackId: String? = null,
    val selectedHutId: String? = null,
    val camera: CameraReadout? = null,
    /** The user asked to see their position on the map (foreground only). */
    val locate: Boolean = false,
    /** The user asked for the magnetic compass on the heading tape (foreground only). */
    val compass: Boolean = false,
    /** Live satellite diagnostics were requested in the Sky tab. */
    val skyLive: Boolean = false,
    val draft: SectionDraft? = null,
    val confirm: Confirm? = null,
) {
    fun selectTab(t: Tab) = copy(tab = t, detent = defaultDetent(t), layersOpen = false, creditsOpen = false, confirm = null,
        skyLive = skyLive && t == Tab.Sky)

    fun cycleDetent() = copy(detent = when (detent) { Detent.Peek -> Detent.Half; Detent.Half -> Detent.Full; Detent.Full -> Detent.Peek })

    fun selectTrack(id: String?) = copy(tab = Tab.Routes, selectedTrackId = id, selectedHutId = null,
        detent = if (id == null) Detent.Half else Detent.Peek, creditsOpen = false, confirm = null,
        draft = draft?.takeIf { it.trackId == id })

    fun selectHut(id: String?) = copy(tab = Tab.Map, selectedHutId = id, selectedTrackId = null, detent = Detent.Peek, creditsOpen = false)

    fun openCredits() = copy(creditsOpen = true, layersOpen = false, detent = Detent.Full)

    fun closeCredits() = copy(creditsOpen = false, detent = defaultDetent(tab))

    fun toggleLayers() = copy(layersOpen = !layersOpen)

    companion object {
        fun defaultDetent(t: Tab) = when (t) {
            Tab.Map -> Detent.Peek
            Tab.Packs, Tab.Routes -> Detent.Half
            Tab.Sky -> Detent.Full
        }
    }
}

/** Inline confirmations shown in the plate, so the map stays visible behind them. */
sealed interface Confirm {
    data class DeletePack(val packId: String) : Confirm
    data class Download(val packId: String, val revision: String) : Confirm
    data object EndRecording : Confirm
}

sealed interface MapCommand {
    data class CenterOn(val lat: Double, val lon: Double, val minZoom: Double = 14.0) : MapCommand
    data class ZoomBy(val delta: Double) : MapCommand
    data object ResetNorth : MapCommand
    data class Frame(val west: Double, val south: Double, val east: Double, val north: Double) : MapCommand
}
