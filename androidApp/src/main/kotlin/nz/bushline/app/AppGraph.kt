package nz.bushline.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nz.bushline.app.doc.DocRepository
import nz.bushline.app.library.LibraryStore
import nz.bushline.shared.tracking.SessionState
import nz.bushline.app.tracking.AndroidTrackingClock
import nz.bushline.app.tracking.CompassHub
import nz.bushline.app.tracking.LocationHub
import nz.bushline.app.tracking.SectionChoice
import nz.bushline.app.tracking.SessionStore
import nz.bushline.app.tracking.TrackingService
import nz.bushline.shared.elevationpolicy.SourceKind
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
    internal val privateRoot = app.noBackupFilesDir
    internal val cacheRoot = app.cacheDir

    internal fun referenceSize() = nz.bushline.app.offline.ReferenceSize.read(privateRoot)

    val tiles = nz.bushline.app.tileapi.TileRuntime(app, appScope)

    /** Topo blocks offline areas keep; never evicted. */
    private val topoPins = nz.bushline.app.topo.TopoPins(File(privateRoot, "topo-pins"), recent = File(cacheRoot, "topo"))

    /** The vector Topo packs the map draws its Topo basemap from. */
    val topo = nz.bushline.app.topo.TopoPacks(File(privateRoot, "topo"), File(cacheRoot, "topo"), tiles.origin,
        { tiles.http }, appScope, pins = topoPins, connected = tiles::online)

    /** Every road and track as one graph, which plan legs follow. */
    val network = nz.bushline.app.topo.WalkNetwork(
        File(privateRoot, "network"), tiles.origin, { plainHttp }, appScope, wholeHttp = tiles::downloadClient,
        canContinue = { !tiles.downloads.unmeteredOnly.value || tiles.net.value.unmetered },
        connected = tiles::online,
    ) {
        tiles.net.value.let { it.online && it.unmetered }
    }

    /** What a Bushline watch app is answered from. */
    val watch = File(privateRoot, "watch").let { root ->
        nz.bushline.app.watch.WatchHost(root, nz.bushline.app.watch.WatchBase(
            root, tiles.origin, { plainHttp }, appScope, wholeHttp = tiles::downloadClient,
            canContinue = { !tiles.downloads.unmeteredOnly.value || tiles.net.value.unmetered },
            connected = tiles::online, unmetered = { tiles.net.value.let { it.online && it.unmetered } },
        ), nz.bushline.app.topo.LocalTopo(topo, topoPins), appScope) { nz.bushline.app.watch.openWatchApp(app) }
    }

    /** DOC reference data: the national snapshot from the current release, else the last one stored on this device. */
    private val docs = DocRepository(appScope, Dispatchers.IO, tiles.release.combine(tiles.checks) { release, _ -> release }, tiles.datasets)
    val doc: StateFlow<nz.bushline.app.doc.DocSnapshot?> = docs.snapshot
    val docChecked: StateFlow<Boolean> = docs.checked

    val places = nz.bushline.app.search.PlaceRepository(appScope, Dispatchers.IO,
        tiles.release.combine(tiles.checks) { release, _ -> release }, tiles.datasets, docs.checked,
        File(privateRoot, "place-names.gz"))

    /** The tile client's origin rules without its HTTP cache: photos and live alerts keep their own copies. */
    private val plainHttp get() = tiles.uncached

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
    val photos = nz.bushline.app.doc.GuidePhotos(nz.bushline.app.doc.PhotoCache(File(cacheRoot, "doc-photos"), tiles.origin, { plainHttp }))

    /** Terrain profiles from the release's elevation layer, read through the same tile client as the map. */
    val profiles = nz.bushline.app.elevation.ProfileService(app, tiles)

    /** Offline areas on the unified tile API: choosing, downloading in the background, updating. */
    val offline = nz.bushline.app.offline.OfflineAreas(app as android.app.Application, tiles, appScope, doc, topo,
        nz.bushline.app.offline.AreaTopo(topoPins, nz.bushline.app.topo.TopoIndex.native))

    private val clock = { AndroidTrackingClock.from(app) }
    /** Told of a lost GPU device by MapLibre's log, which must be heard before any map draws. */
    val mapDevice = nz.bushline.app.map.MapDevice(android.os.SystemClock::elapsedRealtime)
    val location = LocationHub(app, clock)
    val compass = CompassHub(app, clock)
    val sessions = SessionStore(File(privateRoot, "recordings").apply { mkdirs() }, clock, appScope, serial("bushline-recording"))
    val library = LibraryStore(File(privateRoot, "library"), File(privateRoot, "recordings"), appScope, serial("bushline-library"),
        active = sessions::activeJournal)

    private val watchRoutes = nz.bushline.app.watch.WalkRoutes(
        appScope,
        nz.bushline.app.watch.WatchStays({ withTimeoutOrNull(2_000) { docChecked.first { it } }; doc.value }, { guide.value },
            nz.bushline.app.watch.BaseTiles(watch.base.held)::names),
        { line, section -> profiles.here(line, section?.let { SectionChoice.source(it, library.state.value.routes) } ?: SourceKind.GNSS) },
        android.os.SystemClock::elapsedRealtime,
    )

    /** The recording on this phone, for a watch to show and to steer. */
    val watchWalk = nz.bushline.app.watch.PhoneWalk(appScope, sessions, TrackingService.inForeground, watchRoutes) { action, walk -> TrackingService.send(app, action, walk) }

    /** Null in builds that an app store updates. */
    val updates = nz.bushline.app.update.appUpdates(app, appScope, tiles.net) { sessions.state.value.let { it != null && it.state != SessionState.STOPPED } }

    /** The Library, for a watch to list and to follow, and to add to. */
    val watchLibrary = nz.bushline.app.watch.PhoneLibrary(library, watchRoutes)

    val drafts = nz.bushline.app.shell.DraftStore(File(privateRoot, "route-draft.gz"))
    private val checkpoints = kotlinx.coroutines.channels.Channel<nz.bushline.app.shell.PlanDraft?>(kotlinx.coroutines.channels.Channel.CONFLATED)

    fun checkpoint(draft: nz.bushline.app.shell.PlanDraft?) { checkpoints.trySend(draft) }

    /**
     * Live alerts are asked for whenever the app comes to the foreground (which includes starting) and when
     * the network returns; [LiveAlertsSource.refresh] keeps that to once every 15 minutes.
     */
    private fun startLiveAlerts() {
        val refresh = { appScope.launch(Dispatchers.IO) { if (tiles.online()) liveAlerts.refresh() } }
        appScope.launch(Dispatchers.IO) {
            liveAlerts.loadKept()
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                    override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { refresh() }
                })
            }
            tiles.net.map { it.reachable }.distinctUntilChanged().collect { if (it) refresh() }
        }
    }

    fun start() {
        mapDevice.listen()
        // Start loading the renderer while the first Activity and MapView are being built.
        appScope.launch(Dispatchers.IO) { nz.bushline.app.topo.TopoNative.available }
        if (BuildConfig.DEBUG) appScope.launch(Dispatchers.IO) {
            nz.bushline.app.panels.DebugLooks.prefetch()
        }
        tiles.start()
        topo.start()
        network.start()
        watch.start()
        docs.start()
        // Old builds cached a second national geometry file. Local vector tiles use the
        // verified snapshot directly. This directory contains only reproducible map copies.
        appScope.launch(Dispatchers.IO) {
            val old = File(cacheRoot, "doc-map")
            if (old.isDirectory) old.deleteRecursively()
        }
        guides.start()
        places.start()
        startLiveAlerts()
        updates?.start()
        offline.start()
        // Someone who keeps maps for where there is no signal wants legs to route there too.
        appScope.launch(Dispatchers.IO) { tiles.downloads.unmeteredOnly.drop(1).collect { if (!it) { network.reconnected(); watch.base.tryAgain() } } }
        appScope.launch { offline.state.map { it.areas.isNotEmpty() }.distinctUntilChanged().collect { if (it) { network.keepAll(); watch.base.keepAll() } } }
        // A switch to Wi-Fi with a cached release does not necessarily trigger a release check.
        appScope.launch {
            tiles.net.map { it.reachable to it.unmetered }.distinctUntilChanged().drop(1).collect { (reachable, _) ->
                if (reachable) { network.reconnected(); watch.base.tryAgain() }
            }
        }
        // A release check also runs when connectivity comes back. The first one runs in parallel
        // with network.start(), so it needs no second pointer request.
        appScope.launch { tiles.checks.collect { if (it > 1 && tiles.net.value.online) { network.refresh(); watch.base.refresh() } } }
        appScope.launch(Dispatchers.IO) { RetiredPack.clean(app) }
        // The active pointer must settle before listing walks and deciding whether to reopen
        // a route draft. Otherwise a recovered recording can be hidden behind the route editor.
        appScope.launch {
            sessions.recover().join()
            library.start()
        }
        appScope.launch(Dispatchers.IO) {
            for (draft in checkpoints) {
                try { drafts.save(draft) }
                catch (e: Exception) { android.util.Log.w("Bushline", "Cannot checkpoint route draft", e) }
            }
        }
        appScope.launch {
            library.state.map { f -> f.layers.mapNotNull { l -> l.url?.let { runCatching { java.net.URI(it.replace(Regex("[{}]"), "")).host }.getOrNull() } }.toSet() }
                .distinctUntilChanged().collect { tiles.userHosts = it }
        }
        // A walk joins the library as soon as its recording stops.
        appScope.launch { sessions.state.map { it?.state }.distinctUntilChanged().collect { if (it == SessionState.STOPPED) library.rescanWalks() } }
    }
}
