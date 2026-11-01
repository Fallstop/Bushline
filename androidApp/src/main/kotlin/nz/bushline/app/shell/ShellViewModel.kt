package nz.bushline.app.shell

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nz.bushline.app.BushlineApplication
import nz.bushline.app.pack.MapPackState
import nz.bushline.app.pack.PackState
import nz.bushline.app.tracking.LocationAccess
import nz.bushline.app.tracking.LocationDemand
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
    data object Resume : LocationAction
}

@OptIn(ExperimentalCoroutinesApi::class)
class ShellViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = (app as BushlineApplication).graph
    private val _state = MutableStateFlow(ShellState())
    val state: StateFlow<ShellState> = _state.asStateFlow()

    val mapPack: StateFlow<MapPackState> = graph.packs.map
    val pack: StateFlow<PackState> = graph.packs.map.map { m ->
        when (m) {
            MapPackState.Loading -> PackState.Loading
            is MapPackState.Unavailable -> m.bundled
            is MapPackState.Ready -> PackState.Ready(m.handle.pack)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PackState.Loading)

    private val commandChannel = Channel<MapCommand>(Channel.BUFFERED)
    val commands = commandChannel.receiveAsFlow()
    private val permissionChannel = Channel<Array<String>>(Channel.CONFLATED)
    val permissionRequests = permissionChannel.receiveAsFlow()

    private val foreground = MutableStateFlow(false)
    private val blocked = MutableStateFlow(false)
    private val notificationsAllowed = MutableStateFlow(true)
    private var pending: LocationAction? = null
    private var centreOnNextFix = false
    private var notificationsAskedThisLaunch = false

    // Freshness ticks only while the app is visible and something live is on screen.
    private val ticker = combine(foreground, graph.location.live, graph.sessions.state) { fg, loc, rec ->
        fg && (loc.wanted || (rec != null && rec.state != SessionState.STOPPED))
    }.distinctUntilChanged().flatMapLatest { on ->
        if (!on) flowOf<ClockReading?>(null) else flow { while (true) { emit(graph.location.now()); delay(2_000) } }
    }

    val live: StateFlow<LiveUi> = combine(
        combine(graph.location.live, graph.compass.live, graph.sessions.state, ::Triple),
        combine(graph.packs.library, graph.imagery.state, ::Pair), ticker, blocked, notificationsAllowed,
    ) { (loc, compass, rec), (library, imagery), now, blockedNow, notify ->
        LiveUi(loc, compass, rec, library, now, blockedNow, notify, imagery)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LiveUi())

    val actions = LiveActions(
        locate = ::locate,
        toggleCompass = { update { it.copy(compass = !it.compass) } },
        showSatellites = { request(LocationAction.Satellites) },
        startFollowing = { def, title -> request(LocationAction.Follow(def, title)) },
        pauseFollowing = { TrackingService.send(app, TrackingService.ACTION_PAUSE) },
        resumeFollowing = { request(LocationAction.Resume) },
        endFollowing = { update { it.copy(confirm = null) }; TrackingService.send(app, TrackingService.ACTION_STOP) },
        dismissFollowing = { graph.sessions.dismiss() },
        openLocationSettings = { settings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
        openAppSettings = { settings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))) },
        packs = PackActions(
            checkCatalogue = graph.packs::checkCatalogue,
            download = { m -> update { it.copy(confirm = null) }; graph.packs.download(m) },
            pause = graph.packs::pause,
            cancel = graph.packs::cancel,
            resume = { graph.packs.resume(it) },
            discard = { graph.packs.discard(it) },
            delete = { id -> update { it.copy(confirm = null) }; graph.packs.delete(id) },
            select = graph.packs::select,
        ),
    )

    init {
        viewModelScope.launch {
            combine(foreground, _state) { fg, s -> Triple(fg && s.locate, fg && s.skyLive && s.tab == Tab.Sky, fg && s.compass) }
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
                if (centreOnNextFix) { centreOnNextFix = false; command(MapCommand.CenterOn(fix.latitude, fix.longitude)) }
            }
        }
    }

    fun update(transform: (ShellState) -> ShellState) = _state.update(transform)

    fun command(c: MapCommand) { commandChannel.trySend(c) }

    fun frame(b: BoundingBox, padDegrees: Double = 0.0) {
        val e = if (padDegrees > 0) b.expandedBy(padDegrees) else b
        command(MapCommand.Frame(e.west, e.south, e.east, e.north))
    }

    fun onCamera(c: CameraReadout) = _state.update { it.copy(camera = c) }

    /** Sensors run only while visible; grants and notification settings may have changed meanwhile. */
    fun setForeground(on: Boolean) {
        foreground.value = on
        if (on) {
            graph.location.refreshAccess()
            notificationsAllowed.value = NotificationManagerCompat.from(getApplication()).areNotificationsEnabled()
            if (graph.location.live.value.access == LocationAccess.PRECISE) blocked.value = false
        }
    }

    /** [rationale] is shouldShowRequestPermissionRationale(FINE) after the result: false then means "don't ask again". */
    fun onPermissionResult(rationale: Boolean) {
        graph.location.refreshAccess()
        val action = pending.also { pending = null }
        val access = graph.location.live.value.access
        if (access == LocationAccess.PRECISE) {
            blocked.value = false
            action?.let(::run)
        } else {
            blocked.value = !rationale
            // Keep the request visible so the bezel and Sky say "approximate only" rather than "off".
            if (access == LocationAccess.APPROXIMATE && (action == LocationAction.Locate || action == LocationAction.Satellites)) run(action)
        }
        notificationsAllowed.value = NotificationManagerCompat.from(getApplication()).areNotificationsEnabled()
    }

    private fun request(action: LocationAction) {
        val precise = graph.location.live.value.access == LocationAccess.PRECISE
        // Recording controls live in the notification; ask for it once per launch, but never require it.
        val askNotifications = (action is LocationAction.Follow || action == LocationAction.Resume) && !notificationsAskedThisLaunch &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (askNotifications) notificationsAskedThisLaunch = true
        if (precise && !askNotifications) return run(action)
        if (precise && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pending = action
            permissionChannel.trySend(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            return
        }
        // Android stops showing the dialog after repeated refusals; only Settings can change it then.
        if (blocked.value) return actions.openAppSettings()
        pending = action
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (action is LocationAction.Follow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.POST_NOTIFICATIONS
        permissionChannel.trySend(perms.toTypedArray())
    }

    private fun run(action: LocationAction) {
        val app = getApplication<Application>()
        when (action) {
            LocationAction.Locate -> { update { it.copy(locate = true) }; centreOnNextFix = true }
            LocationAction.Satellites -> update { it.copy(skyLive = true) }
            is LocationAction.Follow -> {
                graph.sessions.prepare(action.section, action.title)
                TrackingService.startForeground(app, TrackingService.ACTION_START)
                update { it.copy(tab = Tab.Map, detent = Detent.Peek, draft = null, selectedTrackId = null, selectedHutId = null) }
                val start = nz.bushline.app.tracking.SectionChoice.startPoint(action.section)
                command(MapCommand.CenterOn(start.lat, start.lon))
            }
            LocationAction.Resume -> TrackingService.startForeground(app, TrackingService.ACTION_RESUME)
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
        /** Within 64 physical pixels (about a fingertip) of the camera target counts as already centred. */
        fun isCentred(s: ShellState, p: LatLon): Boolean {
            val c = s.camera ?: return false
            return Geodesy.distance(c.target, p) <= c.metersPerPixel * 64
        }
    }
}
