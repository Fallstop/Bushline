package nz.bushline.app.tileapi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import nz.bushline.app.download.*
import nz.bushline.app.BuildConfig
import nz.bushline.shared.elevation.DemEncoding
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File

/** Process owner. Metadata, installed objects and evictable live responses have distinct roots. */
class TileRuntime(context: Context, private val scope: CoroutineScope) {
    val origin = BuildConfig.API_ORIGIN.takeIf { it.isNotEmpty() }?.let { ApiOrigin.validate(it, BuildConfig.DEBUG) }
    val renderOrigin = origin ?: "https://bushline.invalid"
    val downloads = DownloadNetworks(context)
    private val transport = origin?.let { host ->
        val remote = DebugThrottle.wrap(OriginHttpTransport(host, BuildConfig.DEBUG))
        DownloadTransport { path, headers ->
            if (!online()) throw java.io.IOException("No network")
            remote.get(path, headers)
        }
    } ?: DownloadTransport { _, _ -> throw java.io.IOException("No API origin configured") }
    private val areaTransport = origin?.let {
        DebugThrottle.wrap(OriginHttpTransport(it, BuildConfig.DEBUG, open = downloads::open))
    } ?: transport
    private val root = File(context.noBackupFilesDir, "tile-api").apply { mkdirs() }
    val metadata = MetadataClient(transport, File(root, "metadata"))
    // Serialize rebuilds. Display the parsed release immediately and let subsequent launches
    // pick up the index once the background write has published it.
    private val indexes = Dispatchers.Default.limitedParallelism(1)
    val datasets = DatasetStore(transport, File(root, "datasets"), indexWrites = { job ->
        scope.launch(indexes) { nz.bushline.app.Perf.span("dataset.indexWrite") { job.run() } }
    })
    private val state = MutableStateFlow<VerifiedRelease?>(null)
    val release = state.asStateFlow()
    private val checked = MutableStateFlow(0)
    /**
     * Counts finished release checks. One that finds the release unchanged publishes nothing new in
     * [release], and what retries on every check (a DOC download that failed) follows this instead.
     */
    val checks = checked.asStateFlow()
    private val known = MutableStateFlow(false)
    /** True once the persisted release has been read, so "no release" means none rather than not yet. */
    val loaded = known.asStateFlow()
    @Volatile var areas: AreaStore? = null
        private set
    private val areasOpened = java.util.concurrent.CountDownLatch(1)
    private val _net = MutableStateFlow(NetStatus(checking = origin != null))
    /** Whether the phone has a network and whether Bushline's server answered the last release check on it. */
    val net = _net.asStateFlow()
    /** Whether there is a network, for what draws the map. Being kept from it out of sight is no reason to draw another edition. */
    val reach = net.filterNot { it.blocked }.map { it.online }.distinctUntilChanged()
    private val firstRefresh = MutableStateFlow(false)
    /** True once the first refresh from the server has finished (or at once without an origin); device tests wait for it. */
    val refreshDone = firstRefresh.asStateFlow()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    /** Set from the user's own tile layers; the interceptor lets only these extra hosts through. */
    @Volatile var userHosts: Set<String> = emptySet()
    private val missedOffline = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Whether any tile has been answered as missing since the map was last loaded afresh. */
    val hasMissed get() = missedOffline.get()
    private val reconnected = MutableStateFlow(0)
    /**
     * Counts returns of the network, and taps on Try again, after tiles were answered as missing. MapLibre keeps
     * those answers until the tiles are requested again, so the map reloads its style when this changes.
     */
    val reloads = reconnected.asStateFlow()
    /**
     * Makes the tile client behave as if there were no network, for device tests. MapLibre.setConnected(false)
     * is not that: it stops MapLibre dispatching requests at all, so tiles never load and the map never idles.
     */
    @Volatile internal var offlineForTest = false
    private val country = CountryOverview { name -> context.assets.open(name).use { it.readBytes() } }
    private val client = tileHttpClient(File(context.cacheDir, "live-tiles"), renderOrigin,
        InstalledTiles { r, l, t -> country.resolve(r, l, t, release.value) ?: openedAreas()?.resolve(r, l, t) }, { origin != null }, { userHosts }, ::networkUp,
        missed = { down -> missedOffline.set(true); if (down && validated != null) reloadIfMissed() })
    /** The default network last seen validated, if it still is; a reload follows a return or a new one. */
    @Volatile private var validated: Network? = null

    // Tile requests only read a volatile flag. Querying ConnectivityManager on
    // each request used two binder calls, including on the offline path.
    @Volatile private var internet = false
    private fun networkUp() = !offlineForTest && internet

    private fun link(caps: NetworkCapabilities?, blocked: Boolean = false) {
        internet = !blocked && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val online = !offlineForTest && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val unmetered = !offlineForTest && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        _net.update { it.copy(online = online, blocked = blocked, unmetered = unmetered) }
    }

    /**
     * Reloads by itself only when the network is back, so tiles that failed while it was up (a server not answering)
     * wait for a real return instead of reloading in a loop. A miss from a request that saw the network down
     * just after it came back reloads at once, since no further return would come for it.
     */
    fun reloadIfMissed() { if (networkUp() && missedOffline.getAndSet(false)) reconnected.update { it + 1 } }

    /**
     * Opening the area store re-verifies every installed object, which takes seconds for large areas, so the
     * style no longer waits for it; tile requests do, so an installed tile is never answered as missing.
     */
    internal fun openedAreas(): AreaStore? { areasOpened.await(); return areas }

    /** Called on the offline worker only after the initial recovery has finished. Retrying an
     * unreadable store must never create an empty replacement or delete the person's areas. */
    internal fun retryAreas(): AreaStore? {
        openedAreas()?.let { return it }
        return openStore()?.also { reconnected.update { count -> count + 1 } }
    }

    private fun openStore(): AreaStore? = try {
        nz.bushline.app.Perf.span("release.areas") {
            AreaStore(DownloadStore(File(root, "areas"), areaTransport), metadata)
        }.also { areas = it }
    } catch (e: Exception) {
        android.util.Log.w("TileRuntime", "Could not open offline storage", e)
        null
    }

    /** The map's own tile client, so elevation profiles read tiles under the same installed-first, offline rules. */
    val http: okhttp3.OkHttpClient get() = client
    val uncached by lazy { client.newBuilder().cache(null).build() }
    fun downloadClient() = downloads.client(uncached)

    /** Our renderer fixes the alpha mask as it copies the DEM. Only the
     * stock SDK needs a decoded, re-encoded substitute on the HTTP path. */
    private val mapClient = if (BuildConfig.NATIVE_AVIF) client else
        client.newBuilder().apply { interceptors().add(0, DemFillInterceptor(::reliefSeaLevel)) }.build()
    private fun reliefSeaLevel(layer: String): Int? = state.value?.indices?.firstOrNull { it.layer.id == layer }
        ?.let { DemEncoding.of(it.layer) }?.takeIf { it.drawableByMapLibre }?.let(DemFill::seaLevel)

    internal fun startHttpForTest() { HttpRequestUtil.setOkHttpClient(mapClient) }

    fun start() {
        HttpRequestUtil.setOkHttpClient(mapClient)
        // Native reachability must allow HTTP dispatch; the interceptor enforces offline policy.
        MapLibre.setConnected(true)
        val initialNetwork = connectivity.activeNetwork
        link(connectivity.getNetworkCapabilities(initialNetwork))
        // Validated, so a captive portal or a link with no upstream does not spend the reload.
        // A switch to another validated network (Wi-Fi to mobile) counts as a return: no onLost comes first.
        val parts = NetworkParts<Network, NetworkCapabilities>(initialNetwork) { network, caps, blocked ->
            val now = !blocked && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val returned = now && validated != network
            validated = if (now) network else validated.takeIf { it != network }
            link(caps, blocked)
            if (returned) reloadIfMissed()
            // A first launch offline has no map at all; it should arrive by itself once the network does.
            if (returned) { returnedDuringFirst = !firstRefresh.value; retryIfWanted() }
        }
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            // Use callback arguments. Synchronous queries during onLost can
            // still see the old link and leave the map online in airplane mode.
            override fun onAvailable(network: Network) = parts.available(network)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = parts.capabilities(network, caps)
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = parts.blocked(network, blocked)
            override fun onLost(network: Network) {
                if (validated == network) validated = null
                if (parts.lost(network)) link(null)
            }
        })
        // Recovery verifies installed objects independently of release discovery. Tile requests still
        // wait for it, but its disk work can overlap metadata fetches and the first style construction.
        scope.launch(Dispatchers.IO) {
            try {
                openStore()
            } finally { areasOpened.countDown(); nz.bushline.app.Perf.mark("release.areasReady") }
        }
        val initial = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            state.value = nz.bushline.app.Perf.span("release.decode") { installed() }
            known.value = true
            nz.bushline.app.Perf.mark("release.loaded")
            if (origin != null && online()) {
                state.value = nz.bushline.app.Perf.span("release.refresh") { refreshed() }
                checked.update { it + 1 }
            } else {
                _net.update { it.copy(checking = false) }
            }
            // Free the slot even when startup was offline. The network can
            // return between publishing the local release and this point.
            val self = coroutineContext[Job]
            synchronized(this@TileRuntime) { if (checkJob === self) checkJob = null }
            firstRefresh.value = true
            nz.bushline.app.Perf.mark("release.refreshDone")
            // The network came back while that first check was still failing on the old link; check again.
            if (returnedDuringFirst) { returnedDuringFirst = false; retryIfWanted() }
        }
        synchronized(this) { checkJob = initial }
        initial.start()
    }

    /** One check at a time: taps on Try again while one runs join it rather than queue more. */
    @Synchronized fun refresh() {
        if (origin == null || !online() || checkJob?.isActive == true) return
        checkJob = scope.launch(Dispatchers.IO) { state.value = refreshed(); checked.update { it + 1 } }
    }

    @Volatile private var returnedDuringFirst = false
    private var checkJob: Job? = null
    private var retryJob: Job? = null

    private fun retryIfWanted() {
        if (firstRefresh.value && (checked.value == 0 || _net.value.serverDown || state.value == null)) refresh()
    }

    /** Whether asking the server is worth it. */
    internal fun online() = !offlineForTest && _net.value.reachable

    /** Falls back to the last verified release, but says why: a silent fallback hides server faults. */
    private fun refreshed(): VerifiedRelease? {
        _net.update { it.copy(checking = true) }
        return try {
            metadata.refresh().also { _net.update { it.copy(checking = false, serverDown = false, unreadable = false) } }
        } catch (e: Exception) {
            android.util.Log.w("TileRuntime", "Release refresh failed; using installed metadata", e)
            // Only a transport or HTTP failure on a working connection is the server not answering; a release this
            // build cannot read is logged, not shown as an outage.
            val down = e is java.io.IOException && online()
            _net.update { it.copy(checking = false, serverDown = down, unreadable = e !is java.io.IOException && online()) }
            if (down) retryLater()
            installed()
        }
    }

    /** While the server is not answering, look again after 1, 2, 4… minutes, up to 15, so the line clears by itself. */
    @Synchronized private fun retryLater() {
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            var wait = 60_000L
            while (_net.value.serverDown) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(15 * 60_000L)
                if (_net.value.online) refresh()
            }
        }
    }

    private fun installed(): VerifiedRelease? = runCatching { metadata.lastVerified() }
        .onFailure { android.util.Log.w("TileRuntime", "Persisted release unreadable", it) }.getOrNull()
}

/**
 * [serverDown]: the last release check could not reach the server on a working network. [unreadable]: it
 * reached it, but the release could not be stored or read (a full phone, or a release this build cannot parse).
 */
data class NetStatus(val online: Boolean = true, val serverDown: Boolean = false, val checking: Boolean = false, val unreadable: Boolean = false,
                     /** Wi-Fi or another network that does not charge by the byte: optional downloads wait for one. */
                     val unmetered: Boolean = false,
                     /** Android keeps this app from the network while it is out of sight. The screen, which it then has not, does not say so. */
                     val blocked: Boolean = false) {
    /** Whether a request can get through: the time to ask again for what did not come before. */
    val reachable get() = online && !blocked
}
