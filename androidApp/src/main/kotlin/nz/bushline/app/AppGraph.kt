package nz.bushline.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import nz.bushline.app.doc.DocRepository
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.tracking.SessionState
import nz.bushline.app.tracking.AndroidTrackingClock
import nz.bushline.app.tracking.CompassHub
import nz.bushline.app.tracking.LocationHub
import nz.bushline.app.tracking.SessionStore
import java.io.File
import java.util.concurrent.Executors

/**
 * Process-lifetime owners. Nothing here belongs to an Activity or composition: the download store,
 * the recording journal and the location source must survive rotation and outlive the UI.
 */
class AppGraph(context: Context) {
    private val app = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun serial(name: String) = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }
        .asCoroutineDispatcher()

    /** Location data and boot identities must not travel through backups. */
    private val privateRoot = app.noBackupFilesDir

    val tiles = nz.bushline.app.tileapi.TileRuntime(app, appScope)

    /** Topo blocks offline areas keep; never evicted. */
    private val topoPins = nz.bushline.app.topo.TopoPins(File(privateRoot, "topo-pins"))

    /** The vector Topo packs the map draws its Topo basemap from. */
    val topo = nz.bushline.app.topo.TopoPacks(File(privateRoot, "topo"), File(app.cacheDir, "topo"), tiles.origin, { tiles.http }, appScope, pins = topoPins)

    /** Every road and track as one graph, which plan legs follow. */
    val network = nz.bushline.app.topo.WalkNetwork(File(privateRoot, "network"), tiles.origin, { tiles.http }, appScope) {
        app.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == false
    }.also { nz.bushline.app.shell.PlanLegs.network = it }

    /** DOC reference data: the national snapshot from the current release, else the last one stored on this device. */
    private val docs = DocRepository(appScope, Dispatchers.IO, tiles.release.combine(tiles.checks) { release, _ -> release }, tiles.datasets)
    val doc: StateFlow<nz.bushline.app.doc.DocSnapshot?> = docs.snapshot
    val docChecked: StateFlow<Boolean> = docs.checked
    val docStored: StateFlow<nz.bushline.app.doc.DocFilesRef?> = docs.stored

    /** The tile client's origin rules without its HTTP cache: photos and live alerts keep their own copies. */
    private val plainHttp by lazy { tiles.http.newBuilder().cache(null).build() }

    /** What DOC says about its huts, campsites and walks; loaded after DOC itself, and never in its way. */
    private val guides = nz.bushline.app.doc.DocGuideRepository(appScope, Dispatchers.IO,
        // Joining Wi-Fi is a chance to fetch a newer guide that was left for an unmetered network.
        kotlinx.coroutines.flow.combine(tiles.release, tiles.checks, tiles.net.map { it.unmetered }.distinctUntilChanged()) { r, _, _ -> r },
        tiles.datasets, docs.checked, unmetered = { tiles.net.value.unmetered })

    /** DOC's alerts served live outside releases, with the last copy kept for offline. */
    private val liveAlerts = nz.bushline.app.doc.LiveAlertsSource(File(privateRoot, "tile-api/live"), tiles.origin, { plainHttp })

    /** The guide with whichever alerts were checked more recently: the live copy or the release's. */
    val guide: StateFlow<nz.bushline.app.doc.DocGuide?> = guides.guide.combine(liveAlerts.alerts) { g, live ->
        g?.let { nz.bushline.app.doc.LiveAlertsSource.preferred(it, live) }
    }.stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    /** Guide photos through the tile client's origin rules; their own cache, so they never evict map tiles. */
    val photos = nz.bushline.app.doc.GuidePhotos(nz.bushline.app.doc.PhotoCache(File(app.cacheDir, "doc-photos"), tiles.origin, { plainHttp }))

    /** Terrain profiles from the release's elevation layer, read through the same tile client as the map. */
    val profiles = nz.bushline.app.elevation.ProfileService(app, tiles)

    /** Offline areas on the unified tile API: choosing, downloading in the background, updating. */
    val offline = nz.bushline.app.offline.OfflineAreas(app as android.app.Application, tiles, appScope, doc, topo,
        nz.bushline.app.offline.AreaTopo(topoPins, nz.bushline.app.topo.TopoIndex.native))

    private val clock = { AndroidTrackingClock.from(app) }
    val location = LocationHub(app, clock)
    val compass = CompassHub(app, clock)
    val sessions = SessionStore(File(privateRoot, "recordings").apply { mkdirs() }, clock, appScope, serial("bushline-recording"))
    val library = LibraryStore(File(privateRoot, "library"), File(privateRoot, "recordings"), appScope, serial("bushline-library"),
        active = sessions::activeJournal)

    /**
     * Live alerts are asked for whenever the app comes to the foreground (which includes starting) and when
     * the network returns; [LiveAlertsSource.refresh] keeps that to once every 15 minutes.
     */
    private fun startLiveAlerts() {
        val refresh = { appScope.launch(Dispatchers.IO) { liveAlerts.refresh() } }
        appScope.launch(Dispatchers.IO) {
            liveAlerts.loadKept()
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                    override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { refresh() }
                })
            }
            tiles.net.map { it.online }.distinctUntilChanged().collect { if (it) refresh() }
        }
    }

    fun start() {
        tiles.start()
        topo.start()
        network.start()
        docs.start()
        guides.start()
        startLiveAlerts()
        offline.start()
        // Someone who keeps maps for where there is no signal wants legs to route there too.
        appScope.launch { offline.state.map { it.areas.isNotEmpty() }.distinctUntilChanged().collect { if (it) network.keepAll() } }
        appScope.launch(Dispatchers.IO) { RetiredPack.clean(app) }
        sessions.recover()
        library.start()
        appScope.launch {
            library.state.map { f -> f.layers.mapNotNull { l -> l.url?.let { runCatching { java.net.URI(it.replace(Regex("[{}]"), "")).host }.getOrNull() } }.toSet() }
                .distinctUntilChanged().collect { tiles.userHosts = it }
        }
        // A walk joins the library as soon as its recording stops.
        appScope.launch { sessions.state.map { it?.state }.distinctUntilChanged().collect { if (it == SessionState.STOPPED) library.rescanWalks() } }
    }
}
