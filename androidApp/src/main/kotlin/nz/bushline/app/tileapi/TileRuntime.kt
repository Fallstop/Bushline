package nz.bushline.app.tileapi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import nz.bushline.app.download.*
import nz.bushline.app.BuildConfig
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File

/** Process owner. Metadata, installed objects and evictable live responses have distinct roots. */
class TileRuntime(context: Context, private val scope: CoroutineScope) {
    val origin = BuildConfig.API_ORIGIN.takeIf { it.isNotEmpty() }?.let { ApiOrigin.validate(it, BuildConfig.DEBUG) }
    val renderOrigin = origin ?: "https://bushline.invalid"
    private val transport = origin?.let { OriginHttpTransport(it, BuildConfig.DEBUG) }
        ?: DownloadTransport { _, _ -> throw java.io.IOException("No API origin configured") }
    private val root = File(context.noBackupFilesDir, "tile-api").apply { mkdirs() }
    val metadata = MetadataClient(transport, File(root, "metadata"))
    val datasets = DatasetStore(transport, File(root, "datasets"))
    private val state = MutableStateFlow<VerifiedRelease?>(null)
    val release = state.asStateFlow()
    private val known = MutableStateFlow(false)
    /** True once the persisted release has been read, so "no release" means none rather than not yet. */
    val loaded = known.asStateFlow()
    @Volatile var areas: AreaStore? = null
        private set
    private val areasOpened = java.util.concurrent.CountDownLatch(1)
    private val _net = MutableStateFlow(NetStatus())
    /** Whether the phone has a network and whether Bushline's server answered the last release check on it. */
    val net = _net.asStateFlow()
    private val firstRefresh = MutableStateFlow(false)
    /** True once the first refresh from the server has finished (or at once without an origin); device tests wait for it. */
    val refreshDone = firstRefresh.asStateFlow()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    /** Set from the user's own tile layers; the interceptor lets only these extra hosts through. */
    @Volatile var userHosts: Set<String> = emptySet()
    private val missedOffline = java.util.concurrent.atomic.AtomicBoolean(false)
    private val reconnected = MutableStateFlow(0)
    /**
     * Counts returns of the network after tiles were answered as offline misses. MapLibre keeps those
     * tiles empty until they are requested again, so the map reloads its style when this changes.
     */
    val reloads = reconnected.asStateFlow()
    /**
     * Makes the tile client behave as if there were no network, for device tests. MapLibre.setConnected(false)
     * is not that: it stops MapLibre dispatching requests at all, so tiles never load and the map never idles.
     */
    @Volatile internal var offlineForTest = false
    private val client = tileHttpClient(File(context.cacheDir, "live-tiles"), renderOrigin,
        InstalledTiles { r, l, t -> openedAreas()?.resolve(r, l, t) }, { origin != null }, { userHosts }, ::networkUp,
        missed = { down -> missedOffline.set(true); if (down && validated != null) reloadIfMissed() })
    /** The default network last seen validated, if it still is; a reload follows a return or a new one. */
    @Volatile private var validated: Network? = null

    private fun networkUp() = !offlineForTest && connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /**
     * Reloads only when the network is back, so tiles that failed while it was up (a server not answering)
     * wait for a real return instead of reloading in a loop. A miss from a request that saw the network down
     * just after it came back reloads at once, since no further return would come for it.
     */
    private fun reloadIfMissed() { if (networkUp() && missedOffline.getAndSet(false)) reconnected.update { it + 1 } }

    /**
     * Opening the area store re-verifies every installed object, which takes seconds for large areas, so the
     * style no longer waits for it; tile requests do, so an installed tile is never answered as missing.
     */
    private fun openedAreas(): AreaStore? { areasOpened.await(); return areas }

    /** The map's own tile client, so elevation profiles read tiles under the same installed-first, offline rules. */
    val http: okhttp3.OkHttpClient get() = client

    internal fun startHttpForTest() { HttpRequestUtil.setOkHttpClient(client) }

    fun start() {
        HttpRequestUtil.setOkHttpClient(client)
        // Native reachability must allow HTTP dispatch; the interceptor enforces offline policy.
        MapLibre.setConnected(true)
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            // Validated, so a captive portal or a link with no upstream does not spend the reload.
            // A switch to another validated network (Wi-Fi to mobile) counts as a return: no onLost comes first.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val now = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val returned = now && validated != network
                validated = if (now) network else validated.takeIf { it != network }
                _net.update { it.copy(online = networkUp()) }
                if (returned) reloadIfMissed()
                // A first launch offline has no map at all; it should arrive by itself once the network does.
                if (returned && origin != null && firstRefresh.value && (_net.value.serverDown || state.value == null)) refresh()
            }
            override fun onLost(network: Network) {
                if (validated == network) validated = null
                _net.update { it.copy(online = networkUp()) }
            }
        })
        _net.update { it.copy(online = networkUp()) }
        scope.launch(Dispatchers.IO) {
            state.value = nz.bushline.app.Perf.span("release.decode") { installed() }
            known.value = true
            nz.bushline.app.Perf.mark("release.loaded")
            try {
                areas = nz.bushline.app.Perf.span("release.areas") { AreaStore(DownloadStore(File(root, "areas"), transport), metadata) }
            } finally { areasOpened.countDown() }
            if (origin != null) state.value = refreshed()
            firstRefresh.value = true
        }
    }
    fun refresh() = scope.launch(Dispatchers.IO) { state.value = refreshed() }

    /** Falls back to the last verified release, but says why: a silent fallback hides server faults. */
    private fun refreshed(): VerifiedRelease? {
        _net.update { it.copy(checking = true) }
        return try {
            metadata.refresh().also { _net.update { it.copy(checking = false, serverDown = false) } }
        } catch (e: Exception) {
            android.util.Log.w("TileRuntime", "Release refresh failed; using installed metadata", e)
            // Offline is not a server fault; only a failure with the network up says the server is unreachable.
            _net.update { it.copy(checking = false, serverDown = networkUp()) }
            installed()
        }
    }

    private fun installed(): VerifiedRelease? = runCatching { metadata.lastVerified() }
        .onFailure { android.util.Log.w("TileRuntime", "Persisted release unreadable", it) }.getOrNull()
}

/** [serverDown]: the last release check failed while the phone was online. */
data class NetStatus(val online: Boolean = true, val serverDown: Boolean = false, val checking: Boolean = false)
