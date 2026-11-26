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
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nz.bushline.app.BushlineApplication
import nz.bushline.app.library.ImagePin
import nz.bushline.app.tracking.FollowStatusRules
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
import nz.bushline.app.tracking.RecordingUi
import nz.bushline.app.tracking.TrackingService
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.SectionDefinition
import nz.bushline.shared.tracking.SessionState

/** Something the user asked for that needs precise location first. */
sealed interface LocationAction {
    data object Locate : LocationAction
    data object Satellites : LocationAction
    data class Follow(val section: SectionDefinition, val title: String) : LocationAction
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
    private var centreOnNextFix = false
    /** Like [centreOnNextFix], for a walk just started; dropped once the store shows anything but that walk running. */
    private var centreOnWalk = false
    private var walkBefore: RecordingUi? = null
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
    val live: StateFlow<LiveUi> = combine(
        combine(graph.location.live, pageCompass, graph.sessions.state, ::Triple),
        combine(graph.library.state, graph.library.walks, graph.topo.packs, ::Triple),
        combine(graph.tiles.release, combine(graph.doc, graph.guide, ::Pair), graph.tiles.net, ::Triple), combine(ticker, blocked, notificationsAllowed, ::Triple),
    ) { (loc, compass, rec), (yours, walks, topo), (release, docs, net), (now, blockedNow, notify) ->
        LiveUi(loc, compass, rec, now, blockedNow, notify, release, nz.bushline.app.map.TopoCredit.editions(topo), docs.first, docs.second, yours, walks, net, hasServer)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LiveUi())

    val actions = LiveActions(
        locate = ::locate,
        allowLocation = ::allowLocation,
        declineLocation = { pending = null; closeAsk() },
        requestPosition = { request(LocationAction.Locate) },
        openInternetSettings = { settings(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
        showSatellites = { request(LocationAction.Satellites) },
        startFollowing = { def, title -> request(LocationAction.Follow(def, title)) },
        recordWalk = { request(LocationAction.Record) },
        pauseFollowing = { TrackingService.send(app, TrackingService.ACTION_PAUSE) },
        resumeFollowing = { request(LocationAction.Resume) },
        endFollowing = { update { it.copy(confirm = null) }; TrackingService.send(app, TrackingService.ACTION_STOP) },
        dismissFollowing = { graph.sessions.dismiss() },
        openLocationSettings = { settings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
        openAppSettings = { sentToSettings = true; settings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))) },
        refreshMap = { graph.tiles.refresh() },
        yours = YoursActions(
            savePlace = { p, done -> graph.library.update(done) { f -> f.copy(places = f.places.filterNot { it.id == p.id } + p) } },
            deletePlace = { id -> graph.library.update { f -> f.copy(places = f.places.filterNot { it.id == id }) } },
            saveRoute = { r, done -> graph.library.update(done) { f -> f.copy(routes = f.routes.filterNot { it.id == r.id } + r) } },
            deleteRoute = { id -> graph.library.update { f -> f.copy(routes = f.routes.filterNot { it.id == id }) } },
            deleteWalk = { id -> graph.library.deleteWalk(id) },
            renameWalk = { id, title -> graph.library.renameWalk(id, title) },
            putLayer = { l -> graph.library.update { f -> f.copy(layers = f.layers.map { if (it.id == l.id) l else it }.let { if (it.any { x -> x.id == l.id }) it else it + l }) } },
            removeLayer = { id ->
                graph.library.state.value.layers.firstOrNull { it.id == id }?.file?.let { name ->
                    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { java.io.File(nz.bushline.app.map.LayerFiles.dir(app), name).delete() }
                }
                graph.library.update { f -> f.copy(layers = f.layers.filterNot { it.id == id }) }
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
            combine(foreground, _state) { fg, s -> Triple(fg && s.locate, fg && s.route == Route.Position, fg) }
                .distinctUntilChanged()
                .collect { (map, sky, compass) ->
                    graph.location.setDemand(LocationDemand.MAP, map)
                    graph.location.setDemand(LocationDemand.SKY, sky)
                    graph.compass.setActive(compass)
                }
        }
        viewModelScope.launch {
            graph.location.live.collect { loc ->
                val fix = loc.fix ?: return@collect
                // A position kept from earlier would send the map somewhere you no longer are.
                val walking = centreOnWalk && graph.sessions.state.value?.state == SessionState.ACTIVE
                if ((centreOnNextFix || walking) && FollowStatusRules.isFresh(fix, graph.location.now())) {
                    centreOnNextFix = false; centreOnWalk = false; command(MapCommand.CenterOn(fix.latitude, fix.longitude))
                }
            }
        }
        // The summary of an earlier walk may still be showing when Record is pressed; only a later state counts.
        viewModelScope.launch {
            graph.sessions.state.collect { s -> if (s !== walkBefore && s?.state != SessionState.ACTIVE) centreOnWalk = false }
        }
    }

    fun update(transform: (ShellState) -> ShellState) = _state.update(transform)

    fun command(c: MapCommand) { commandChannel.trySend(c) }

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
    val savedCamera: CameraReadout? = cameraPrefs.getString("camera", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }
        ?.takeIf { it.size == 4 }?.let { (lat, lon, zoom, bearing) -> CameraReadout(LatLon(lat, lon), zoom, bearing, 0.0) }

    init {
        // The basemap is a standing choice, like the camera, so it survives a restart.
        cameraPrefs.getString("basemap", null)?.let { b -> Basemap.entries.firstOrNull { it.name == b } }?.let { b -> _state.update { it.copy(basemap = b) } }
        viewModelScope.launch { _state.map { it.basemap }.distinctUntilChanged().collect { b -> cameraPrefs.edit { putString("basemap", b.name) } } }
        if (!cameraPrefs.getBoolean("hillshade", true)) _state.update { it.copy(overlays = it.overlays.copy(hillshade = false)) }
        viewModelScope.launch { _state.map { it.overlays.hillshade }.distinctUntilChanged().collect { h -> cameraPrefs.edit { putBoolean("hillshade", h) } } }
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
        if (idle) cameraPrefs.edit { putString("camera", "${c.target.lat},${c.target.lon},${c.zoom},${if (_state.value.headingUp) 0.0 else c.bearing}") }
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
            LocationAction.Locate -> { update { it.copy(locate = true) }; centreOnNextFix = true }
            LocationAction.Satellites -> update { it.open(Route.Position) }
            is LocationAction.Follow -> {
                centreOnWalk = false
                graph.sessions.prepare(action.section, action.title)
                TrackingService.startForeground(app, TrackingService.ACTION_START)
                update { it.home() }
                val start = nz.bushline.app.tracking.SectionChoice.startPoint(action.section)
                command(MapCommand.CenterOn(start.lat, start.lon))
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
                update { it.home() }
                if (fresh != null) command(MapCommand.CenterOn(fresh.latitude, fresh.longitude))
                else { walkBefore = graph.sessions.state.value; centreOnWalk = true }
            }
            LocationAction.Resume -> TrackingService.startForeground(app, TrackingService.ACTION_RESUME)
        }
    }

    /** In heading-up mode the map turns with the phone, against true north, a degree at a time. */
    private fun headingUp() = viewModelScope.launch {
        var last = Double.NaN
        combine(graph.compass.live, _state.map { it.headingUp }.distinctUntilChanged()) { c, on -> c.takeIf { on } }
            .collect { c ->
                val at = graph.location.live.value.fix?.point ?: _state.value.camera?.target
                val h = nz.bushline.app.tracking.TrueNorth.of(c?.reading, at) ?: return@collect
                if (last.isNaN() || kotlin.math.abs(((h.degrees - last + 540) % 360) - 180) >= 0.2) {
                    last = h.degrees
                    command(MapCommand.Rotate(h.degrees))
                }
            }
    }

    private fun locate() {
        val s = _state.value
        val fix = graph.location.live.value.fix
        when {
            !s.locate -> request(LocationAction.Locate)
            fix == null -> update { it.copy(locate = false) }
            isCentred(s, fix.point) -> update { it.copy(locate = false) }
            else -> command(MapCommand.CenterOn(fix.latitude, fix.longitude))
        }
    }

    private fun settings(intent: Intent) = getApplication<Application>().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override fun onCleared() {
        graph.location.setDemand(LocationDemand.MAP, false)
        graph.location.setDemand(LocationDemand.SKY, false)
        graph.compass.setActive(false)
    }

    companion object {
        private const val WELCOMED = "welcomed"
        private const val BLOCKED = "locationBlocked"
        private const val BLOCKED_AT = "locationBlockedAt"
        private const val DENIED_ONCE = "locationDeniedOnce"
        private const val QUIET_REFUSALS = "locationQuietRefusals"

        /** Within 64 physical pixels (about a fingertip) of the camera target counts as already centred. */
        fun isCentred(s: ShellState, p: LatLon): Boolean {
            val c = s.camera ?: return false
            return Geodesy.distance(c.target, p) <= c.metersPerPixel * 64
        }
    }
}
