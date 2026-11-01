package nz.bushline.app.pack

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStopped
import nz.bushline.app.download.DownloadStore
import nz.bushline.app.download.DownloadControl
import nz.bushline.app.download.DownloadTransport
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.pack.PackManifest
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Remembers the user's map choice across restarts. */
interface SelectionPrefs {
    fun load(): String?
    fun save(value: String)
}

/**
 * Application-owned pack library: the bundled fixture, the single [DownloadStore] in its own private
 * directory, hosted catalogue fetches and the map's reader handle. Every store call runs on [io], a
 * single thread, because the store serializes on its monitor and a long install would otherwise
 * block whichever thread called it.
 */
class PackRepository(
    private val scope: CoroutineScope,
    private val storeDir: File,
    val server: PackServer,
    private val bundledInstaller: suspend () -> PackState,
    private val assetExists: (String) -> Boolean,
    private val prefs: SelectionPrefs,
    private val io: CoroutineDispatcher,
    private val network: CoroutineDispatcher = Dispatchers.IO,
    private val openStore: (File, DownloadTransport) -> DownloadStore = { dir, t -> DownloadStore(dir, t) },
    private val catalogueLoader: (suspend () -> List<HostedManifest>)? = null,
    private val checkRelease: () -> Unit = {},
    private val readiness: (PackManifest) -> Readiness = { RenderBinding.evaluate(it, assetExists) },
) {
    private var testCatalogue: List<HostedManifest>? = null
    private val _library = MutableStateFlow(LibraryState(
        catalogue = if (server.configured) CatalogueState.Idle else CatalogueState.NotConfigured,
        selection = MapSource.decode(prefs.load()),
    ))
    val library: StateFlow<LibraryState> = _library.asStateFlow()
    private val _map = MutableStateFlow<MapPackState>(MapPackState.Loading)
    val map: StateFlow<MapPackState> = _map.asStateFlow()

    @Volatile private var store: DownloadStore? = null
    private var bundledPack: InstalledPack? = null
    private var current: MapPackHandle? = null
    private val controls = ConcurrentHashMap<String, DownloadControl>()
    private val messages = ConcurrentHashMap<String, String>()
    private val selecting = Mutex()

    fun start() = scope.launch {
        val bundled = bundledInstaller()
        bundledPack = (bundled as? PackState.Ready)?.pack
        _library.update { it.copy(bundled = bundled) }
        withContext(io) {
            store = try { openStore(storeDir, server) } catch (e: Exception) {
                _library.update { it.copy(store = StoreStatus.Unavailable("Downloaded packs couldn't be opened on this device.")) }
                null
            }
        }
        refresh()
        resolveSelection()
    }

    fun select(source: MapSource) {
        prefs.save(source.encode())
        _library.update { it.copy(selection = source, selectionProblem = null) }
        scope.launch { resolveSelection() }
    }

    fun checkCatalogue() {
        val loader: (suspend () -> List<HostedManifest>)? = catalogueLoader ?: testCatalogue?.let { entries -> { entries } }
        if (loader == null) {
            checkRelease()
            _library.update { it.copy(catalogue = CatalogueState.NotConfigured) }
        } else {
            _library.update { it.copy(catalogue = CatalogueState.Loading) }
            scope.launch {
            val next = withContext(network) {
                try { CatalogueState.Loaded(loader().map(::available), 0) }
                catch (e: Exception) { CatalogueState.Failed(friendly(e)) }
            }
            _library.update { it.copy(catalogue = next) }
            }
        }
    }

    /** Starts or resumes; one transfer at a time, matching the store's sequential design. */
    fun download(manifest: HostedManifest) {
        val id = manifest.packId
        if (_library.value.busy || store == null) return
        if (!readiness(manifest.fixtureProjection()).renderable) return
        val control = DownloadControl()
        controls[id] = control
        messages.remove(id)
        putJob(JobUi(id, manifest.revision, manifest.fixtureProjection().coverageLabel, DownloadState.RUNNING, 0, manifest.totalUniqueBytes, live = true))
        scope.launch(io) {
            val s = store ?: return@launch
            val job = coroutineContext.job
            try {
                val durable = HashMap(s.durableBytes(manifest))
                putProgress(id, durable.values.sum())
                s.installBlocking(manifest, { job.ensureActive(); control.check() }) { p ->
                    durable[p.sha256] = p.durableBytes
                    putProgress(id, durable.values.sum())
                }
            } catch (e: DownloadStopped) {
                Unit
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                messages[id] = friendly(e)
            } finally {
                controls.remove(id)
            }
            refresh()
            if (_library.value.selection == MapSource.Downloaded(id)) resolveSelection()
        }
    }

    fun pause(packId: String) { controls[packId]?.pause() }
    fun cancel(packId: String) { controls[packId]?.cancel() }

    fun resume(packId: String) = scope.launch {
        val manifest = withContext(io) { store?.jobs()?.firstOrNull { it.manifest.packId == packId }?.manifest } ?: return@launch
        download(manifest)
    }

    fun discard(packId: String) = scope.launch {
        if (controls.containsKey(packId)) return@launch
        withContext(io) { store?.discardJob(packId) }
        messages.remove(packId)
        refresh()
    }

    /** The map is moved off the pack first; its objects stay pinned by the lease until that view is destroyed. */
    fun delete(packId: String) = scope.launch {
        if (controls.containsKey(packId)) return@launch
        if (_library.value.selection == MapSource.Downloaded(packId)) {
            prefs.save(MapSource.Bundled.encode())
            _library.update { it.copy(selection = MapSource.Bundled) }
            resolveSelection()
        }
        withContext(io) { store?.deletePack(packId) }
        refresh()
    }

    private suspend fun refresh() = withContext(io) {
        val s = store ?: return@withContext
        try {
            val downloaded = s.installedIds().mapNotNull { id -> s.installedManifest(id)?.let(::downloaded) }
            val jobs = s.jobs().map { j ->
                val m = j.manifest
                JobUi(m.packId, m.revision, m.fixtureProjection().coverageLabel, j.state, s.durableBytes(m).values.sum(),
                    m.totalUniqueBytes, messages[m.packId], live = controls.containsKey(m.packId))
            }
            val usage = s.usage()
            _library.update { it.copy(store = StoreStatus.Ready, downloaded = downloaded, jobs = jobs, usage = usage) }
        } catch (e: Exception) {
            _library.update { it.copy(store = StoreStatus.Unavailable("Downloaded packs couldn't be read on this device.")) }
        }
    }

    private suspend fun resolveSelection(): Unit = selecting.withLock {
        while (true) {
            val wanted = _library.value.selection
            val existing = current
            if (existing != null && matches(existing.pack, wanted)) return@withLock
            val next: MapPackHandle? = when (wanted) {
                MapSource.Bundled -> bundledPack?.let { MapPackHandle(it) }
                is MapSource.Downloaded -> withContext(io) { openDownloaded(wanted.packId) }
            }
            if (next == null && wanted is MapSource.Downloaded) {
                prefs.save(MapSource.Bundled.encode())
                _library.update { it.copy(selection = MapSource.Bundled, selectionProblem = "That pack couldn't be opened, so the included map is shown.") }
                continue
            }
            // Superseded while opening: drop this handle and resolve the newer choice.
            if (_library.value.selection != wanted) { next?.release(); continue }
            current = next
            _map.value = if (next != null) MapPackState.Ready(next) else MapPackState.Unavailable(_library.value.bundled)
            existing?.release()
            return@withLock
        }
    }

    private fun matches(p: InstalledPack, wanted: MapSource) = when (wanted) {
        MapSource.Bundled -> p.origin == PackOrigin.Bundled
        is MapSource.Downloaded -> p.origin is PackOrigin.Downloaded && p.manifest.packId == wanted.packId &&
            (p.origin as PackOrigin.Downloaded).revision == _library.value.downloaded(wanted.packId)?.revision
    }

    private fun openDownloaded(packId: String): MapPackHandle? {
        val s = store ?: return null
        val ready = s.installedManifest(packId)?.let { readiness(it.fixtureProjection()) } ?: return null
        if (!ready.renderable) return null
        val lease = runCatching { s.acquire(packId) }.getOrNull() ?: return null
        return try {
            MapPackHandle(HostedPackAdapter.adapt(lease, ready)) {
                // Runs after the map view is destroyed; close and reclaim on the store thread.
                scope.launch(io) {
                    lease.close()
                    runCatching { store?.collectGarbage() }
                    refresh()
                }
            }
        } catch (e: Exception) {
            lease.close()
            null
        }
    }

    private fun available(m: HostedManifest): AvailablePack {
        val projection = m.fixtureProjection()
        return AvailablePack(m, projection, readiness(projection), PackCoverage.parse(m.sourceManifestJson))
    }

    private fun downloaded(m: HostedManifest): DownloadedPack {
        val projection = m.fixtureProjection()
        return DownloadedPack(m, projection, readiness(projection), PackCoverage.parse(m.sourceManifestJson))
    }

    private fun putJob(job: JobUi) = _library.update { s -> s.copy(jobs = s.jobs.filterNot { it.packId == job.packId } + job) }

    private fun putProgress(packId: String, durable: Long) = _library.update { s ->
        s.copy(jobs = s.jobs.map { if (it.packId == packId) it.copy(durableBytes = durable, state = DownloadState.RUNNING, live = true) else it })
    }

    /** Instrumentation only: points the store at a controlled server (or none) and resets catalogue state to match. */
    internal fun useServerForTest(transport: DownloadTransport?, manifests: List<HostedManifest>? = null) {
        testCatalogue = manifests
        server.replaceForTest(transport)
        _library.update { it.copy(catalogue = if (server.configured) CatalogueState.Idle else CatalogueState.NotConfigured) }
    }

    /** Test hook: the handle the map currently draws. */
    internal fun currentHandle(): MapPackHandle? = current

    /** Test hook standing in for process death: releases the store's OS lock without touching its files. */
    internal suspend fun closeForTest() = withContext(io) { store?.close(); store = null }

    companion object {
        fun friendly(e: Throwable): String = when {
            e is NoPackServer -> "Pack downloads aren't available in this version of Bushline."
            e is IOException -> "Couldn't reach the pack server. Check your connection and try again."
            e.message == "Insufficient storage" -> "Not enough free space on this device for this pack."
            e.message?.contains("integrity", ignoreCase = true) == true || e.message?.contains("validator") == true ->
                "Downloaded data failed verification and was not kept. Try again."
            else -> "The download stopped because of an unexpected problem. Try again."
        }
    }
}
