package nz.bushline.app.shell

import androidx.core.content.edit
import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.BushlineApplication
import nz.bushline.app.library.ImagePin
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.TrackingService
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState

/** Something the user asked for that needs precise location first. */
sealed interface LocationAction {
    data object Locate : LocationAction
    data object Satellites : LocationAction
    data class Follow(val section: SectionDefinition, val title: String, val start: LatLon) : LocationAction
    data object Record : LocationAction
    data object Resume : LocationAction
}

/** Read together so the map never sees "known" before the release that came with it. */
data class MapRelease(val known: Boolean, val release: nz.bushline.app.tileapi.VerifiedRelease?)

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class ShellViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as BushlineApplication).graph
    private val _state = MutableStateFlow(ShellState())
    val state: StateFlow<ShellState> = _state.asStateFlow()
    val planTaps = PlanTaps(viewModelScope, ::update)
    val network get() = graph.network
    val mapDevice get() = graph.mapDevice.generation
    val drawingBoundary = graph.offline.draft.map { it?.editing == true }.distinctUntilChanged()

    fun boundaryPoint(at: LatLon) {
        graph.offline.draft.update { area -> area?.edit { it.add(nz.bushline.shared.tileapi.Point(at.lon, at.lat)) } }
    }

    fun addPoint(router: PlanLegs?, at: LatLon, label: String?, hut: Boolean) {
        val plan = state.value.plan ?: return
        val snapToPaths = plan.snapForEdit()
        if (!snapToPaths && planTaps.idle) {
            update { s -> if (s.plan?.session == plan.session) s.copy(plan = s.plan.put(at, label)) else s }
            return
        }
        val snap: (() -> LatLon)? = if (!snapToPaths) null else ({
            val engine = router ?: PlanLegs(graph.doc.value, network.takeIf { it.name.value != null })
            engine.place(at, plan, hut)
        })
        planTaps.enqueue(plan.session, at, label, plan.editing, snap)
    }

    /** The release the map draws, or null with known = false until the persisted release has been read. */
    val mapRelease: StateFlow<MapRelease> = combine(graph.tiles.loaded, graph.tiles.release) { known, r -> MapRelease(known || r != null, r) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MapRelease(false, null))

    private val commandChannel = Channel<MapCommand>(Channel.BUFFERED)
    val commands = commandChannel.receiveAsFlow()
    private val permissionChannel = Channel<Array<String>>(Channel.CONFLATED)
    val permissionRequests = permissionChannel.receiveAsFlow()

    private val foreground = MutableStateFlow(false)
    private val blocked = MutableStateFlow(false)
    private val notificationsAllowed = MutableStateFlow(true)
    private var pending: LocationAction? = null
    private var askedFrom = LocationAccess.NONE
    private val refusals by lazy {
        Refusals(cameraPrefs.getBoolean(DENIED_ONCE, false), cameraPrefs.getInt(QUIET_REFUSALS, 0)) { d, q ->
            cameraPrefs.edit { putBoolean(DENIED_ONCE, d); putInt(QUIET_REFUSALS, q) }
        }
    }
    private var sentToSettings = false
    private var notificationsAskedThisLaunch = false

    // Freshness ticks only while the app is visible and something live is on screen.
    private val ticker = combine(foreground, graph.location.live, graph.sessions.state) { fg, loc, rec ->
        fg && (loc.wanted || (rec != null && rec.state != SessionState.STOPPED))
    }.distinctUntilChanged().flatMapLatest { on ->
        if (!on) flowOf<ClockReading?>(null) else flow { while (true) { emit(graph.location.now()); delay(2_000) } }
    }

    /** Whether this build can fetch a release at all; without one only installed metadata can draw. */
    val hasServer: Boolean = graph.tiles.origin != null
    /**
     * Only the Position page reads the compass as text, twice a second; the tape reads it at full rate.
     * Fed to every page, each reading recomposed the whole screen, which showed as a hitch in a moving map.
     */
    private val pageCompass = _state.map { Route.Position in it.stack }.distinctUntilChanged().flatMapLatest { shown ->
        if (shown) graph.compass.live.sample(500).onStart { emit(graph.compass.live.value) } else flowOf(nz.bushline.app.tracking.LiveCompass())
    }
    /** Keep the full geometry only while its route (or an editor/tool over it) is open. */
    private val openRoute = combine(graph.library.state, _state.map { s ->
        (s.stack.lastOrNull { it is Route.SavedRoute } as? Route.SavedRoute)?.id
    }.distinctUntilChanged()) { library, id ->
        id?.let { library.routes.firstOrNull { it.id == id && it.archive != null } }
    }.distinctUntilChanged().mapLatest { entry ->
        if (entry == null) null else withContext(Dispatchers.IO) {
            val full = runCatching { graph.library.open(entry).also { it.parts } }
                .onFailure { android.util.Log.w("Bushline", "Could not open saved route", it) }.getOrNull()
            OpenRoute(entry, full)
        }
    }

    private val openWalk = combine(graph.library.walks, _state.map { s ->
        (s.stack.lastOrNull { it is Route.Recording } as? Route.Recording)?.id
    }.distinctUntilChanged()) { walks, id ->
        id?.let { walks.firstOrNull { it.id == id && it.index != null } }
    }.distinctUntilChanged().mapLatest { entry ->
        if (entry == null) null else withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            val full = try {
                graph.library.open(entry) { context.ensureActive() }
            } catch (e: Exception) {
                context.ensureActive()
                android.util.Log.w("Bushline", "Could not open recorded walk", e)
                null
            }
            OpenWalk(entry, full)
        }
    }

    // At rest a position brings only its time. The next tick reads that, and nothing is drawn for it alone.
    private val sensors = combine(graph.location.live.distinctUntilChanged { a, b -> b.onlyLater(a) }, pageCompass,
        graph.sessions.state.distinctUntilChanged { a, b -> a != null && b?.onlyLater(a) == true }) { _, compass, _ -> compass }

    val live: StateFlow<LiveUi> = combine(
        sensors,
        combine(
            combine(graph.library.state, openRoute, graph.library.problem, ::Triple),
            combine(graph.library.walks, openWalk, ::Pair), graph.topo.packs, ::Triple,
        ),
        combine(mapRelease, combine(graph.doc, graph.guide, ::Pair), graph.tiles.net, ::Triple), combine(ticker, blocked, notificationsAllowed, ::Triple),
        combine(graph.places.catalog, graph.places.busy, combine(graph.watch.refused, graph.watch.there, ::Pair), ::Triple),
    ) { compass, (yours, walks, topo), (release, docs, net), (now, blockedNow, notify), (places, loading, watch) ->
        LiveUi(graph.location.live.value, compass, graph.sessions.state.value, now, blockedNow, notify, release.release, nz.bushline.app.map.TopoCredit.editions(topo), docs.first, docs.second,
            yours.first, walks.first, net, hasServer, places, loading, yours.second, walks.second, yours.third, watch.first, watch.second, overviewOnly = release.known && release.release == null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LiveUi())

    val actions = LiveActions(
        locate = ::locate,
        allowLocation = ::allowLocation,
        declineLocation = { pending = null; closeAsk() },
        requestPosition = { request(LocationAction.Locate) },
        openInternetSettings = { settings(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
        showSatellites = { request(LocationAction.Satellites) },
        startFollowing = { def, title, start -> request(LocationAction.Follow(def, title, start)) },
        recordWalk = { request(LocationAction.Record) },
        pauseFollowing = { TrackingService.send(app, TrackingService.ACTION_PAUSE) },
        reanchor = { graph.sessions.reanchor(it) },
        resumeFollowing = { request(LocationAction.Resume) },
        endFollowing = { update { it.copy(confirm = null) }; TrackingService.send(app, TrackingService.ACTION_STOP) },
        dismissFollowing = {
            graph.sessions.dismiss()
            update { if (it.planning) it else it.resumeInterrupted() }
        },
        openLocationSettings = { settings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
        openAppSettings = { sentToSettings = true; settings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))) },
        refreshMap = { graph.tiles.refresh(); graph.tiles.reloadIfMissed(); graph.topo.recheck(); graph.topo.retryTiles() },
        showOnWatch = { wish ->
            viewModelScope.launch {
                if (!graph.watch.show.show(wish)) android.widget.Toast.makeText(app, "Couldn’t reach the watch", android.widget.Toast.LENGTH_LONG).show()
            }
        },
        yours = YoursActions(
            savePlace = { p, done -> graph.library.update(done) { f -> f.copy(places = f.places.filterNot { it.id == p.id } + p) } },
            deletePlace = { id -> graph.library.update { f -> f.copy(places = f.places.filterNot { it.id == id }) } },
            saveRoute = { route, revision, done ->
                graph.appScope.launch { done(graph.library.saveRoute(route, revision)) }
            },
            deleteRoute = { id -> graph.library.update { f -> f.copy(routes = f.routes.filterNot { it.id == id }) } },
            deleteWalk = { id -> graph.library.deleteWalk(id) },
            renameWalk = { id, title -> graph.library.renameWalk(id, title) },
            putLayer = { l -> graph.library.update { f -> f.copy(layers = f.layers.map { if (it.id == l.id) l else it }.let { if (it.any { x -> x.id == l.id }) it else it + l }) } },
            alignImage = { layer, corners, done ->
                viewModelScope.launch { done(graph.library.alignImage(layer, corners)) }
            },
            removeLayer = { id ->
                val name = graph.library.state.value.layers.firstOrNull { it.id == id }?.file
                graph.library.update({ saved ->
                    if (saved && name != null && graph.library.state.value.layers.none { it.file == name }) {
                        graph.appScope.launch(Dispatchers.IO) { java.io.File(nz.bushline.app.map.LayerFiles.dir(app), name).delete() }
                    }
                }) { f -> f.copy(layers = f.layers.filterNot { it.id == id }) }
            },
            pinImage = { uri, name, corners, done ->
                viewModelScope.launch {
                    val l = ImagePin.pin(getApplication(), uri, name, corners) ?: return@launch done(false)
                    graph.library.update({ ok ->
                        if (!ok) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { java.io.File(nz.bushline.app.map.LayerFiles.dir(app), l.file!!).delete() }
                        done(ok)
                    }) { f -> f.copy(layers = f.layers + l) }
                }
            },
        ),
    )

    init {
        headingUp()
        viewModelScope.launch {
            _state.first { s -> when (s.route) {
                Route.Home -> s.detent != Detent.Peek || s.query.isNotEmpty() || s.focusSearch
                Route.About, Route.Offline, Route.FindPoint, is Route.Lookup -> true
                else -> false
            } }
            graph.places.request()
        }
        viewModelScope.launch {
            combine(foreground, _state) { fg, s -> Triple((fg && s.locate) to s.keepCentred, fg && s.route == Route.Position, fg) }
                .distinctUntilChanged()
                .collect { (map, sky, compass) ->
                    graph.location.setMapDemand(map.first, map.second)
                    graph.location.setDemand(LocationDemand.SKY, sky)
                    graph.compass.setActive(compass)
                }
        }
        viewModelScope.launch {
            var acquired = false
            combine(foreground, _state.map { it.keepCentred }.distinctUntilChanged(),
                graph.location.live.map { if (it.rejection == null) it.fix else null }.distinctUntilChanged()
            ) { visible, locked, fix -> if (visible && locked) fix else null }
                .distinctUntilChanged().collect { fix ->
                    val state = _state.value
                    if (fix == null || !state.keepCentred) {
                        acquired = false
                    } else if (FollowStatusRules.isFresh(fix, graph.location.now())) {
                        positionTarget(state.camera, fix.point, acquired)?.let { commandChannel.trySend(it) }
                        acquired = true
                    }
                }
        }
        // The service owns its own GPS demand. A camera lock requested during a walk
        // must never leave a location request running after the walk.
        viewModelScope.launch {
            var last: SessionState? = null
            graph.sessions.state.map { it?.state }.distinctUntilChanged().collect { state ->
                if (state != SessionState.ACTIVE && !_state.value.locate) releaseCamera()
                val from = last.also { last = state }
                update { it.recordingTurned(from, state) }
            }
        }
    }

    fun update(transform: (ShellState) -> ShellState) = _state.update(transform)

    fun open(link: GeoLink) {
        releaseCamera()
        when (link) {
            is GeoLink.Pin -> {
                update { it.open(Route.Pin(link.at, label = link.label)) }
                command(MapCommand.CenterOn(link.at.lat, link.at.lon))
            }
            is GeoLink.Search -> update { it.open(Route.Lookup(link.text)) }
            is GeoLink.Doc -> update { it.open(Route.SharedDoc(link)) }
        }
    }

    fun releaseCamera() {
        if (_state.value.keepCentred) update { it.copy(keepCentred = false) }
    }

    fun command(c: MapCommand) {
        if ((c is MapCommand.Frame && c.unlessShown.isEmpty()) || c is MapCommand.CenterOn || c is MapCommand.ZoomBy) releaseCamera()
        commandChannel.trySend(c)
    }

    fun frame(b: BoundingBox, padDegrees: Double = 0.0) {
        val e = if (padDegrees > 0) b.expandedBy(padDegrees) else b
        command(MapCommand.Frame(e.west, e.south, e.east, e.north))
    }

    /**
     * The camera for the instruments while it moves: bearing and scale are current, the target only as of the
     * last change in either. [state] follows the camera at rest, so pages don't recompose per frame.
     */
    private val _liveCamera = MutableStateFlow<CameraReadout?>(null)
    val liveCamera: StateFlow<CameraReadout?> = _liveCamera.asStateFlow()

    private val cameraPrefs = app.getSharedPreferences("map", android.content.Context.MODE_PRIVATE)

    /** Where the map was last at rest, so the app reopens there. */
    var savedCamera: CameraReadout? = cameraPrefs.getString("camera", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }
        ?.takeIf { it.size == 4 }?.let { (lat, lon, zoom, bearing) -> CameraReadout(LatLon(lat, lon), zoom, bearing, 0.0) }
        private set

    init {
        // The basemap is a standing choice, like the camera, so it survives a restart.
        viewModelScope.launch {
            _state.map { Route.NewArea in it.stack }.distinctUntilChanged().collect { choosing ->
                if (!choosing) graph.offline.draft.value = null
            }
        }
        viewModelScope.launch {
            graph.library.loaded.first { it }
            if (graph.library.readOnly) return@launch
            val recovered = withContext(Dispatchers.IO) {
                val stored = runCatching { graph.drafts.load(graph.library.state.value.routes, graph.library::open) }
                    .onFailure { android.util.Log.w("Bushline", "Cannot reopen route draft", it) }.getOrNull()
                val source = stored?.sourceTrack
                if (source == null) stored else {
                    graph.docChecked.first { it }
                    val original = graph.doc.value?.track(source)?.let(PlanMath::trackDraft)
                    stored.copy(kept = original?.kept, keptFollow = true)
                }
            }
            if (recovered != null) {
                _state.first { s -> Route.Welcome !in s.stack &&
                    (s.route != Route.Home || (s.query.isEmpty() && s.detent == Detent.Peek)) }
                update { s -> s.recoverPlan(recovered, graph.sessions.state.value != null) }
            }
            _state.map { it.checkpoint }
                .distinctUntilChanged(::sameDraft).collect { graph.checkpoint(it) }
        }
        cameraPrefs.getString("basemap", null)?.let { b -> Basemap.entries.firstOrNull { it.name == b } }?.let { b -> _state.update { it.copy(basemap = b) } }
        viewModelScope.launch { _state.map { it.basemap }.distinctUntilChanged().collect { b -> cameraPrefs.edit { putString("basemap", b.name) } } }
        if (!cameraPrefs.getBoolean("hillshade", true)) _state.update { it.copy(overlays = it.overlays.copy(hillshade = false)) }
        viewModelScope.launch { _state.map { it.overlays.hillshade }.distinctUntilChanged().collect { h -> cameraPrefs.edit { putBoolean("hillshade", h) } } }
        _state.update { state -> state.copy(overlays = state.overlays.copy(
            huts = cameraPrefs.getBoolean("huts", true), campsites = cameraPrefs.getBoolean("campsites", true))) }
        viewModelScope.launch {
            _state.map { it.overlays.huts to it.overlays.campsites }.distinctUntilChanged().drop(1).collect { (huts, camps) ->
                cameraPrefs.edit { putBoolean("huts", huts); putBoolean("campsites", camps) }
            }
        }
        if (cameraPrefs.contains("docTracks")) _state.update { it.copy(overlays = it.overlays.copy(docTracks = cameraPrefs.getBoolean("docTracks", true))) }
        viewModelScope.launch { _state.map { it.overlays.docTracks }.distinctUntilChanged().collect { d -> if (d != null) cameraPrefs.edit { putBoolean("docTracks", d) } } }
        // With nothing saved the map opens on the whole country, or on you when that is already allowed.
        if (savedCamera == null) {
            val nz = nz.bushline.app.map.MapCamera.MAINLAND
            command(MapCommand.Frame(nz.west, nz.south, nz.east, nz.north, animate = false))
            graph.location.refreshAccess()
            if (graph.location.live.value.access == LocationAccess.PRECISE) run(LocationAction.Locate)
        }
        blocked.value = cameraPrefs.getBoolean(BLOCKED, false)
        viewModelScope.launch { blocked.drop(1).collect { b -> cameraPrefs.edit { putBoolean(BLOCKED, b) } } }
        val stored = if (cameraPrefs.contains(WELCOMED)) cameraPrefs.getBoolean(WELCOMED, false) else null
        if (stored == null) cameraPrefs.edit { putBoolean(WELCOMED, FirstRun.welcomed(null, savedCamera != null)) }
        if (!FirstRun.welcomed(stored, savedCamera != null)) {
            _state.update { it.open(Route.Welcome) }
            viewModelScope.launch {
                _state.first { Route.Welcome !in it.stack }
                cameraPrefs.edit { putBoolean(WELCOMED, true) }
            }
        }
    }

    fun onCamera(c: CameraReadout, idle: Boolean) {
        // A pan changes neither what the tape nor the ruler shows; publishing every frame of one still woke
        // Compose on the thread that moves the map. The step is finer than anything the ruler draws.
        val shown = _liveCamera.value
        if (idle || shown == null || c.bearing != shown.bearing ||
            kotlin.math.abs(kotlin.math.ln(c.metersPerPixel / shown.metersPerPixel)) > 0.001) _liveCamera.value = c
        if (idle || _state.value.camera == null) _state.update { it.copy(camera = c) }
        if (idle) {
            val centre = c.screenCentre
            val bearing = if (_state.value.headingUp) 0.0 else c.bearing
            savedCamera = CameraReadout(centre, c.zoom, bearing, 0.0)
            cameraPrefs.edit { putString("camera", "${centre.lat},${centre.lon},${c.zoom},$bearing") }
        }
    }

    /** Full-rate compass for the heading tape only. */
    val compass: StateFlow<nz.bushline.app.tracking.LiveCompass> = graph.compass.live

    /** Sensors run only while visible; grants and notification settings may have changed meanwhile. */
    fun setForeground(on: Boolean) {
        foreground.value = on
        if (on) {
            graph.location.refreshAccess()
            notificationsAllowed.value = NotificationManagerCompat.from(getApplication()).areNotificationsEnabled()
            val changed = blocked.value && cameraPrefs.getString(BLOCKED_AT, null) != graph.location.live.value.access.name
            if (sentToSettings || changed) { sentToSettings = false; refusals.backFromSettings(); blocked.value = false }
            if (graph.location.live.value.access == LocationAccess.PRECISE) {
                blocked.value = false
                refusals.granted()
                // Back from Settings with location now allowed: carry on with what the user was doing.
                if (_state.value.route is Route.LocationAsk) { closeAsk(); pending?.let { pending = null; run(it) } }
            }
        }
    }

    /** [rationale] is shouldShowRequestPermissionRationale(FINE) after the result: false then means "don't ask again". */
    fun onPermissionResult(rationale: Boolean) {
        graph.location.refreshAccess()
        closeAsk()
        val action = pending.also { pending = null }
        val access = graph.location.live.value.access
        if (access == LocationAccess.PRECISE) {
            blocked.value = refusals.blocked(askedFrom, access, rationale)
            action?.let(::run)
        } else {
            blocked.value = refusals.blocked(askedFrom, access, rationale)
            // Saved with the access it was judged at; a change made outside Bushline (in Settings, or Android's reset of
            // unused apps, which also restarts the process) means Android may ask again.
            cameraPrefs.edit { putString(BLOCKED_AT, access.name) }
            // Keep the request visible so the bezel and Sky say "approximate only" rather than "off".
            if (access == LocationAccess.APPROXIMATE && (action == LocationAction.Locate || action == LocationAction.Satellites)) run(action)
        }
        notificationsAllowed.value = NotificationManagerCompat.from(getApplication()).areNotificationsEnabled()
    }

    private fun request(action: LocationAction) {
        val precise = graph.location.live.value.access == LocationAccess.PRECISE
        val askNotifications = wantsNotifications(action)
        if (precise && !askNotifications) return run(action)
        if (precise) {
            pending = action
            notificationsAskedThisLaunch = true
            permissionChannel.trySend(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            return
        }
        // Say why before Android asks; the page offers Settings instead once Android has stopped asking.
        pending = action
        val why = when (action) {
            LocationAction.Locate -> LocationWhy.Position
            LocationAction.Satellites -> LocationWhy.Satellites
            is LocationAction.Follow, LocationAction.Record, LocationAction.Resume -> LocationWhy.Record
        }
        update { s -> if (s.route is Route.LocationAsk) s.copy(stack = s.stack.dropLast(1) + Route.LocationAsk(why)) else s.open(Route.LocationAsk(why)) }
    }

    private fun allowLocation() {
        val action = pending ?: return closeAsk()
        // Android stops showing the dialog after repeated refusals; only Settings can change it then.
        if (blocked.value) return actions.openAppSettings()
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (wantsNotifications(action)) { perms += Manifest.permission.POST_NOTIFICATIONS; notificationsAskedThisLaunch = true }
        askedFrom = graph.location.live.value.access
        permissionChannel.trySend(perms.toTypedArray())
    }

    /** Recording controls live in the notification; it is asked for once per launch, but never required. */
    private fun wantsNotifications(action: LocationAction) =
        (action is LocationAction.Follow || action == LocationAction.Record || action == LocationAction.Resume) && !notificationsAskedThisLaunch &&
            ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    private fun closeAsk() = update { s -> if (s.route is Route.LocationAsk) s.back() else s }

    private fun run(action: LocationAction) {
        val app = getApplication<Application>()
        when (action) {
            LocationAction.Locate -> update { it.copy(locate = true, keepCentred = true) }
            LocationAction.Satellites -> update { it.open(Route.Position) }
            is LocationAction.Follow -> {
                graph.sessions.prepare(action.section, action.title)
                TrackingService.startForeground(app, TrackingService.ACTION_START)
                // Show the start while waiting for GPS. This is part of following the walk,
                // so it must not release the camera like a deliberate pan or search would.
                if (!_state.value.keepCentred) commandChannel.trySend(MapCommand.CenterOn(action.start.lat, action.start.lon))
                update { it.recordingHome().copy(keepCentred = true) }
            }
            LocationAction.Record -> {
                // Named from where you are now, else from the first position recorded; an older one may be a drive away.
                val fresh = graph.location.live.value.fix?.takeIf { FollowStatusRules.isFresh(it, graph.location.now()) }
                val doc = graph.doc
                val named = fresh?.let { WalkNames.at(it.point, doc.value) }
                // Held by the app-wide store until the first position, so it captures the DOC flow and not this view model.
                graph.sessions.prepareWalk(named ?: WalkNames.dated(System.currentTimeMillis()),
                    if (named == null) { p -> WalkNames.at(p, doc.value) } else null)
                TrackingService.startForeground(app, TrackingService.ACTION_START)
                update { it.recordingHome().copy(keepCentred = true) }
            }
            LocationAction.Resume -> {
                TrackingService.startForeground(app, TrackingService.ACTION_RESUME)
                update { it.copy(keepCentred = true) }
            }
        }
    }

    /** In heading-up mode the map turns with the phone, against true north, a degree at a time. */
    private fun headingUp() = viewModelScope.launch {
        var last = Double.NaN
        combine(graph.compass.live, _state.map { it.headingUp }.distinctUntilChanged()) { c, on -> c.takeIf { on } }
            .collect { c ->
                val at = graph.location.live.value.fix?.point ?: _state.value.camera?.target
                val h = nz.bushline.app.tracking.TrueNorth.of(c?.reading, at)
                // Turning it off sends the map back to north, so the same heading must turn it again.
                if (h == null) last = Double.NaN
                else if (last.isNaN() || kotlin.math.abs(((h.degrees - last + 540) % 360) - 180) >= 0.2) {
                    last = h.degrees
                    command(MapCommand.Rotate(h.degrees))
                }
            }
    }

    private fun locate() {
        val s = _state.value
        when {
            s.keepCentred -> update { it.copy(locate = false, keepCentred = false) }
            s.locate || graph.sessions.state.value?.state == SessionState.ACTIVE -> update { it.copy(keepCentred = true) }
            else -> request(LocationAction.Locate)
        }
    }

    private fun settings(intent: Intent) = getApplication<Application>().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override fun onCleared() {
        graph.location.setMapDemand(false, false)
        graph.location.setDemand(LocationDemand.SKY, false)
        graph.compass.setActive(false)
    }

    companion object {
        private const val WELCOMED = "welcomed"
        private const val BLOCKED = "locationBlocked"
        private const val BLOCKED_AT = "locationBlockedAt"
        private const val DENIED_ONCE = "locationDeniedOnce"
        private const val QUIET_REFUSALS = "locationQuietRefusals"

    }
}
