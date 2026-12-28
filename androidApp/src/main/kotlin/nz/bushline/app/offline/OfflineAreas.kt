package nz.bushline.app.offline

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.download.DownloadControl
import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.DownloadStopped
import nz.bushline.app.tileapi.AreaStore
import nz.bushline.app.tileapi.TileRuntime
import nz.bushline.app.tileapi.VerifiedRelease
import nz.bushline.app.topo.TopoPacks
import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.offline.AreaQuote
import nz.bushline.shared.offline.AreaQuotes
import nz.bushline.shared.tileapi.TileReceipt
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** Whatever keeps the process allowed to transfer: the user-initiated job while it runs. */
interface TransferHost {
    fun progress(title: String, done: Long, total: Long)
    fun finish(reschedule: Boolean)
}

/**
 * Application-owned offline areas on the unified tile API. Every store call runs on one worker
 * thread; a transfer runs on its own thread because it holds the store's monitor throughout, so
 * nothing on the worker may touch the store while [running] is set.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class OfflineAreas(
    private val app: Application, private val tiles: TileRuntime, private val scope: CoroutineScope, doc: StateFlow<DocSnapshot?>,
    private val topo: TopoPacks, private val topoAreas: AreaTopo,
) {
    private fun thread(name: String) = Executors.newSingleThreadExecutor { Thread(it, name).apply { isDaemon = true } }.asCoroutineDispatcher()
    private val worker = thread("bushline-areas")
    private val transferThread = thread("bushline-area-transfer")
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    internal val verification = AreaCheck()
    private val records = AreaRecords(File(app.noBackupFilesDir, "tile-api/area-info"))
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val scheduler = AreaJobs(app)
    private val pieces = AreaFills(topoAreas.pins) { sha -> if (::areas.isInitialized) areas.store.partialFile(sha) else null }

    private lateinit var areas: AreaStore
    private var storeReady = false
    private var recs = mutableMapOf<String, AreaRecord>()
    private var snap = StoreSnap()
    private var offers = emptyMap<String, UpdateUi>()
    /** Why an area stopped and needs the user (Retry or Discard). */
    private val failures = mutableMapOf<String, String>()
    /** Why a wanted area is not moving yet; it still starts by itself. */
    private val notes = mutableMapOf<String, String>()
    /** Server errors in a row per area; a persistently failing server must not hold the queue forever. */
    private val serverErrors = mutableMapOf<String, Int>()
    private val decoded = mutableMapOf<String, VerifiedRelease>()
    private val quotes = mutableMapOf<String, AreaQuote?>()
    @Volatile private var host: TransferHost? = null
    @Volatile private var running: Running? = null
    private var transfer: Job? = null
    /** The user just asked for downloads (Resume, app opened): a pending job waiting out a backoff is replaced. */
    private var nudge = false

    val unmeteredOnly get() = tiles.downloads.unmeteredOnly

    fun setUnmeteredOnly(on: Boolean) {
        tiles.downloads.setUnmeteredOnly(on)
        post {
            nudge = true
            if (tiles.downloads.waiting) {
                running?.takeIf { it.host != null }?.control?.pause()
                host?.let { host = null; it.finish(false) }
            }
        }
    }

    private val probe = TileProbe(tiles.origin, tiles::online)
    val configured = tiles.origin != null
    private val _state = MutableStateFlow(OfflineUi(configured = configured))
    val state: StateFlow<OfflineUi> = _state.asStateFlow()
    val draft = MutableStateFlow<AreaDraft?>(null)
    /** Each unfinished download as ground pieces and their durable bytes, for the map. */
    val fills get() = pieces.fills

    val quote: StateFlow<QuoteUi?> = combine(draft.map { it?.takeUnless(AreaDraft::editing)?.copy(name = null, drawing = null) }.distinctUntilChanged(), tiles.release,
        state.map { Triple(it.installedHashes, it.areas.map { a -> a.name }, it.topoDiskBytes) }.distinctUntilChanged(), doc, topo.latest,
    ) { d, r, (hashes, names, _), docs, packs ->
        Quoting(d, r, hashes, names.toSet(), docs, packs)
    }.combine(tiles.net.map { it.online }.distinctUntilChanged()) { q, _ -> q }.transformLatest { q ->
        if (q.draft == null) return@transformLatest emit(null)
        delay(120)
        val free = state.value.usage?.let { (app.noBackupFilesDir.usableSpace - it.safetyReserveBytes).coerceAtLeast(0) }
        // Lay out the choices before any network requests. On first entry the
        // sheet itself changes the map frame. The superseded work is cancelled.
        val estimate = withContext(Dispatchers.Default) { q.compute(free, topoAreas::quote) }
        if (estimate?.quote == null) return@transformLatest emit(estimate)
        emit(estimate.copy(measuring = true))
        emit(withContext(Dispatchers.Default) { q.measure(free, topoAreas::quote, probe, estimate) })
    }.stateIn(scope, SharingStarted.Eagerly, null)

    fun start() {
        scope.launch(worker) {
            open(tiles.openedAreas())
            while (true) {
                attempt(commands.receive())
                while (true) attempt(commands.tryReceive().getOrNull() ?: break)
                if (storeReady) attempt { settle() }
            }
        }
        scope.launch { tiles.release.drop(1).collect { post { offers = offers(it) } } }
        scope.launch { topo.retries.collect { post {} } }
        scope.launch { topo.latest.drop(1).collect { post { offers = offers(tiles.release.value) } } }
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { post {} }
            override fun onLost(network: Network) { post {} }
        })
        scope.launch {
            tiles.reach.collect {
                if (it) topo.recheck() else topo.offline()
            }
        }
        scope.launch {
            tiles.net.map { it.unmetered }.distinctUntilChanged().drop(1).collect {
                post { if (tiles.downloads.waiting) running?.takeIf { it.host != null }?.control?.pause() }
            }
        }
        // Scheduling a user-initiated job is only allowed while the app is visible.
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { post { nudge = true } }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    private suspend fun open(store: AreaStore?) {
        try {
            areas = store ?: throw IOException("Area store unavailable")
            recs = records.load().toMutableMap()
            // Receipts whose record was lost stay visible and deletable.
            val found = read()
            AreaUiBuilder.orphans(found, recs.keys).forEach { put(it) }
            (found.jobs.keys - found.installed.keys - recs.keys).forEach { areas.discard(it) }
            (topoAreas.pins.ids() - recs.keys).forEach { topoAreas.pins.remove(it) }
            settle()
            storeReady = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open offline maps", e)
            _state.value = OfflineUi(opening = false, configured = configured,
                problem = "Couldn’t open offline maps. Check this phone’s storage and try again.")
        }
    }

    fun retryOpening() {
        commands.trySend {
            if (!storeReady) {
                _state.value = OfflineUi(configured = configured)
                open(tiles.retryAreas())
            }
        }
    }

    private fun post(block: suspend () -> Unit) { commands.trySend { if (storeReady) block() } }
    private suspend fun attempt(block: suspend () -> Unit) = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
        Log.w(TAG, "Offline area command failed", e)
    }

    /**
     * Records the drafted area and queues it. [ring] is the one the shown size was quoted for, not a
     * newer frame. False when the draft was already confirmed, e.g. by a second tap as the page leaves.
     */
    fun confirm(name: String, quoted: QuoteUi): Boolean {
        if (state.value.opening || state.value.problem != null) return false
        val current = draft.value ?: return false
        val ring = quoted.ring ?: return false
        if (quoted.problem != null || quoted.quote?.plan == null || !quoted.matches(current) || quoted !== quote.value) return false
        if (!draft.compareAndSet(current, null)) return false
        post { record(name, quoted.selected, ring, quoted.tiles) }
        return true
    }

    private fun record(name: String, selected: Set<String>, ring: List<nz.bushline.shared.tileapi.Point>, tiles: List<TileReceipt>) {
        val id = AreaRecords.newId(System.currentTimeMillis(), kotlin.random.Random.nextLong())
        val rec = AreaRecord(id, name.trim().ifEmpty { "Offline area" }, ring, selected, System.currentTimeMillis(), wanted = true, pendingTiles = tiles)
        put(rec)
        if (running == null) prepare(rec)
    }

    fun pause(id: String) = post {
        recs[id]?.let { put(it.copy(wanted = false)) }
        running?.takeIf { it.id == id }?.control?.pause()
    }
    /** The notification's Pause: everything queued stops wanting to run. */
    fun pauseAll() = post {
        recs.values.filter { it.wanted }.forEach { put(it.copy(wanted = false)) }
        running?.control?.pause()
    }
    fun resume(id: String) = post { nudge = true; failures.remove(id); serverErrors.remove(id); recs[id]?.let { put(it.copy(wanted = true)) } }
    fun cancel(id: String) = post {
        recs[id]?.let { put(it.copy(wanted = false)) }
        running?.takeIf { it.id == id }?.control?.cancel()
    }
    fun rename(id: String, name: String) = post {
        recs[id]?.let { put(it.copy(name = name.trim().ifEmpty { it.name })) }
        running?.takeIf { it.id == id }?.name = recs[id]?.name ?: return@post
    }
    fun checkArea(id: String) = post {
        verification.start(id, transfer != null, areas, topoAreas.pins, snap, TOPO_LAYER in recs[id]?.layers.orEmpty())
    }

    fun update(id: String) = post { verification.clear(id); recs[id]?.let { put(it.copy(wanted = true, updateRequested = true)) }; if (running == null) recs[id]?.let { prepare(it) } }

    /** Drops a pending download; an area that was never installed goes with it. */
    fun discard(id: String) = post {
        exclusive(id) {
            areas.discard(id)
            topoAreas.pins.discardPending(id)
            if (failures[id]?.contains("no longer on the server") == true) { tiles.refresh(); scope.launch(Dispatchers.IO) { topo.refresh() } }
            failures.remove(id); notes.remove(id)
            val rec = recs[id] ?: return@exclusive
            if (snap.installed[id] == null) forget(id) else put(rec.copy(wanted = false, updateRequested = false))
        }
    }
    fun delete(id: String) = post { exclusive(id) { areas.delete(id); failures.remove(id); notes.remove(id); forget(id) } }

    /** The job started: transfers may run until [detach]. */
    fun attach(h: TransferHost) { commands.trySend { if (storeReady) host = h else h.finish(false) } }
    /** The system stopped the job. Areas stay wanted, so the rescheduled job resumes them from the journal. */
    fun detach(h: TransferHost) {
        running?.takeIf { it.host === h }?.control?.pause()
        // A transfer may have started for [h] between the stop and this command.
        post { if (host === h) host = null; running?.takeIf { it.host === h }?.control?.pause() }
    }
    /** The user stopped the job from Android's task manager: that is a pause, not something to restart. */
    fun stoppedByUser(h: TransferHost) { pauseAll(); detach(h) }

    /** Runs [block] with the store free: a transfer of [id] stops, any other one pauses and later resumes. */
    private suspend fun exclusive(id: String, block: () -> Unit) {
        running?.let { r -> if (r.id == id) r.control.cancel() else r.control.pause() }
        transfer?.join()
        // The transfer may have just installed: decide on the store as it is now.
        snap = read()
        block()
    }

    /** What a full phone cannot write down is shown all the same, with the reason, and can be tried again. */
    private fun put(rec: AreaRecord) { recs[rec.id] = rec; records.save(rec) }
    private fun forget(id: String) { verification.clear(id); records.delete(id); recs.remove(id); topoAreas.pins.remove(id) }
    private fun read(): StoreSnap {
        val snapshot = StoreSnap.read(areas, ::decode, topoAreas.pins)
        probe.retained = buildList {
            for (r in snapshot.installed.values) addAll(r.manifest.tiles)
            for (job in snapshot.jobs.values) addAll(job.manifest.tiles)
        }
        topo.coverage(snapshot.topo.areas.mapNotNull { (id, pins) ->
            val ring = recs[id]?.ring ?: return@mapNotNull null
            pins.installed?.let { TopoPacks.Footprint(ring, it.packs) }
        })
        val current = buildSet {
            for ((id, r) in snapshot.installed) add("$id/${r.manifest.revision}")
            for ((id, job) in snapshot.jobs) add("$id/${job.manifest.revision}")
        }
        decoded.keys.retainAll(current)
        quotes.keys.removeAll { key -> key.substringBeforeLast('/').substringBeforeLast('/') !in current }
        return snapshot
    }
    private fun offers(release: VerifiedRelease?) = AreaUiBuilder.offers(recs, snap, release) { topoAreas.offer(it, snap.topo.areas[it.id], topo.latest.value) }

    private suspend fun settle() {
        if (transfer == null) {
            snap = read()
            offers = offers(tiles.release.value)
        }
        publish()
        pump()
    }

    private fun publish() {
        val waiting = when {
            !networkUp() -> JobPhase.WaitingForNetwork
            tiles.downloads.waiting -> JobPhase.WaitingForUnmetered
            else -> JobPhase.Starting
        }
        _state.value = AreaUiBuilder.build(recs, snap, running, failures, notes, offers, waiting, configured, tiles.release.value?.release?.id) { rec, r ->
            val topoFacts = topoAreas.installed(snap.topo.areas[rec.id])
            quotes.getOrPut("${rec.id}/${r.manifest.revision}/${rec.layers.sorted()}/${topoFacts?.bytes}") {
                runCatching {
                    val q = AreaQuotes.prepare(r.metadata.indices.filter { it.layer.id !in RETIRED_LAYERS }, rec.ring)
                        .withTiles(r.manifest.tiles).select(rec.layers, r.hashes)
                    q.copy(layers = q.layers + listOfNotNull(topoFacts))
                }.getOrNull()
            }
        }
        pieces.refresh(recs, snap.jobs.mapValues { it.value.manifest }, snap.durable, ::decode, running, snap.hashes, snap.installed.keys)
    }

    private fun pump() {
        if (transfer != null) return
        val h = host
        for (next in recs.values.filter { it.wanted }.sortedBy { it.created }) {
            if (snap.readyHere(next)) {
                return start(next, Work(snap.jobs[next.id]?.manifest, snap.topoPending(next.id) != null), null)
            }
            if (h == null) {
                val replace = nudge.also { nudge = false }
                val bytes = (snap.jobs[next.id]?.manifest?.totalUniqueBytes ?: 0) + (snap.topoPending(next.id)?.fetch ?: 0)
                if (!scheduler.ensure(bytes, replace, unmeteredOnly.value)) {
                    notes[next.id] = "Android didn't start the download. Open Bushline to continue."
                    publish()
                }
                return
            }
            if (tiles.downloads.waiting) {
                host = null
                h.finish(true)
                return
            }
            val work = prepare(next) ?: continue
            return start(next, work, h)
        }
        // Nothing can start: finish, rescheduling while areas still wait (for the release) so the job backs off.
        if (h != null) { host = null; h.finish(recs.values.any { it.wanted }) }
        else scheduler.cancelWaiting()
        publish()
    }

    /** What a transfer does: the store job's objects, then (if [topo]) the area's planned Topo blocks. */
    private class Work(val manifest: HostedManifest?, val topo: Boolean)

    /**
     * A durable PAUSED store job with exact objects and a durable Topo plan, so the space checks and plans
     * happen up front. Null when there is nothing to do or it must wait.
     */
    private fun prepare(rec: AreaRecord): Work? {
        val job = snap.jobs[rec.id]
        val release = tiles.release.value
        val installed = snap.installed[rec.id]
        val packs = topo.latest.value
        val pins = snap.topo.areas[rec.id]
        val needStore = when {
            job != null -> rec.updateRequested && release != null && snap.jobReleases[rec.id] != release.release.id
            installed == null -> true
            else -> rec.updateRequested && release != null && (installed.metadata.release.id != release.release.id || installed.missing.isNotEmpty())
        }
        val names = packs.map { it.pointer.name }
        val needTopo = TOPO_LAYER in rec.layers && when {
            pins?.pending != null -> pins.pending.missingIndex || (rec.updateRequested && packs.isNotEmpty() && pins.pending.packs != names)
            pins?.installed == null -> true
            else -> rec.updateRequested && packs.isNotEmpty() && (pins.installed.packs != names || pins.installed.missing > 0 || pins.installed.missingIndex)
        }
        if (!needStore && !needTopo && job == null && pins?.pending == null) { put(rec.copy(wanted = false, updateRequested = false)); return null }
        if ((needStore && release == null) || (needTopo && packs.isEmpty())) { notes[rec.id] = "Waiting for the map server"; return null }
        return try {
            if (needStore && job == null && installed != null && installed.metadata.release.id == release?.release?.id) {
                // Same edition. Preserve the exact window and hashes of the
                // original area, even when the chooser's defaults have changed.
                try {
                    areas.store.installBlocking(installed.manifest, check = { throw DownloadStopped(DownloadState.PAUSED) })
                } catch (_: DownloadStopped) {}
            } else if (needStore) {
                val indices = release!!.indices.filter { it.layer.id in rec.layers && it.layer.id !in RETIRED_LAYERS }
                val precise = rec.tilesFor(indices, job?.manifest?.tiles ?: installed?.manifest?.tiles.orEmpty())
                if (precise.size < rec.pendingTiles.size) throw CoverageChanged()
                val plan = rec.plan(indices, snap.hashes, installed?.hashes.orEmpty(), precise)
                if (job != null) areas.discard(rec.id)
                val revision = "${release.release.id.take(56)}.${rec.next}"
                put(rec.copy(next = rec.next + 1))
                try { areas.install(rec.id, revision, plan, release, tiles = precise, check = { throw DownloadStopped(DownloadState.PAUSED) }) } catch (_: DownloadStopped) {}
            }
            if (needTopo) topoAreas.plan(rec.id, packs, rec.ring)
            // Only now is the update planned; a failure before this keeps it requested for Retry.
            recs[rec.id]?.let { put(it.copy(updateRequested = false, pendingTiles = emptyList())) }
            failures.remove(rec.id); notes.remove(rec.id)
            snap = read()
            Work(snap.jobs[rec.id]?.manifest, snap.topoPending(rec.id) != null).takeIf { it.manifest != null || it.topo }
        } catch (e: Exception) {
            Log.w(TAG, "Preparing ${rec.id} failed", e)
            failures[rec.id] = describe(e)
            // The full phone that stopped it cannot write this down either.
            try { recs[rec.id]?.let { put(it.copy(wanted = false)) } } catch (e: IOException) { Log.w(TAG, "Not saved: ${rec.id}", e) }
            snap = read()
            null
        }
    }

    private fun start(rec: AreaRecord, work: Work, h: TransferHost?) {
        val unique = work.manifest?.components.orEmpty().map { it.objectRef }.distinctBy { it.sha256 }
        val base = unique.filter { it.sha256 in snap.hashes }.sumOf { it.bytes }
        val pending = snap.topoPending(rec.id)
        val r = Running(rec.id, h, DownloadControl(), snap.durable[rec.id].orEmpty(), base, unique.sumOf { it.bytes }, rec.name, rec.ring,
            pending?.fetch ?: 0, pending?.done ?: 0)
        val startDone = r.done
        running = r
        failures.remove(rec.id); notes.remove(rec.id)
        publish()
        var last = 0L
        fun report() {
            val now = System.nanoTime()
            if (now - last >= 500_000_000L) {
                last = now
                h?.progress(r.name, r.done, r.size)
                pieces.live(r)
                _state.update { s -> s.copy(areas = s.areas.map { a -> if (a.id == rec.id) a.copy(job = a.job?.copy(doneBytes = r.done)) else a }) }
            }
        }
        val order = if (h == null) null else work.manifest?.let { pieces.order(decode(rec.id, it).indices, it) }
        transfer = scope.launch(transferThread) {
            val result = runCatching {
                // Topo first: while the store job is unfinished the area reads as downloading, and it finishes last.
                if (work.topo) topoAreas.pins.fetch(rec.id, { url, bytes ->
                    if (h == null) throw DownloadStopped(DownloadState.PAUSED)
                    topo.range(url, bytes, tiles.downloadClient())
                }, { r.control.check() }, r::topoKept) { r.topoProgress(it); report() }
                work.manifest?.let { m ->
                    if (h == null) areas.store.finishLocalArea(rec.id) { r.control.check() }
                    else areas.store.installBlocking(m, { r.control.check() }, order) { p -> r.progress(p.sha256, p.durableBytes); report() }
                    areas.refresh()
                }
            }
            post { ended(rec.id, result.exceptionOrNull(), progressed = r.done > startDone) }
        }
    }

    private fun ended(id: String, failure: Throwable?, progressed: Boolean) {
        // Errors spread over a download that keeps advancing are not a server in trouble.
        if (progressed) serverErrors.remove(id)
        transfer = null; running = null
        val rec = recs[id] ?: return
        when {
            failure == null -> { serverErrors.remove(id); put(rec.copy(wanted = false, updateRequested = false)) }
            failure is nz.bushline.app.download.WaitingForUnmetered -> {
                host?.let { host = null; it.finish(true) }
            }
            failure is DownloadStopped -> if (failure.state == DownloadState.CANCELLED) put(rec.copy(wanted = false))
            // A full disk also surfaces as an IOException; retrying that forever would hide the reason.
            failure is IOException && full() -> {
                failures[id] = NO_SPACE; put(rec.copy(wanted = false))
            }
            // Network trouble: stay wanted and let the job scheduler retry with backoff when it can.
            transientHttp(failure) && serverErrors.merge(id, 1, Int::plus)!! >= SERVER_RETRIES -> {
                serverErrors.remove(id); failures[id] = "The map server is having trouble. Retry later."; put(rec.copy(wanted = false))
            }
            failure is IOException || transientHttp(failure) -> {
                notes[id] = if (failure is IOException) "Connection lost; will retry" else "Map server busy; will retry"
                host?.let { host = null; it.finish(true) }
            }
            else -> {
                Log.w(TAG, "Download $id failed", failure)
                // A dropped release means this phone's metadata is stale too; fresh metadata makes the next offer good.
                if (failure.message?.startsWith("Object HTTP 404") == true) { tiles.refresh(); scope.launch(Dispatchers.IO) { topo.refresh() } }
                failures[id] = describe(failure, update = snap.installed[id] != null); put(rec.copy(wanted = false))
            }
        }
    }

    private fun decode(id: String, m: HostedManifest): VerifiedRelease =
        decoded.getOrPut("$id/${m.revision}") { tiles.metadata.decode(m) }

    private fun networkUp() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /** A proxy or server hiccup (5xx) or rate limit (429): the scheduler's backoff is the right answer. */
    private fun transientHttp(e: Throwable) = e.message?.let { m -> m.startsWith("Object HTTP 5") || m == "Object HTTP 429" } == true

    private fun full() = app.noBackupFilesDir.usableSpace < LOW_SPACE

    private class CoverageChanged : Exception()

    private fun describe(e: Throwable, update: Boolean = false): String = when {
        e is CoverageChanged -> "Map data changed while this area was queued. Discard it and choose the area again for its new size."
        e.message == "Insufficient storage" || e is IOException && full() -> NO_SPACE
        e.message?.startsWith("Object HTTP 404") == true ->
            if (update) "This update is no longer on the server. Discard it to get the latest one."
            else "The server no longer has this version. Discard it and download the area again."
        e.message?.contains("integrity") == true || e.message?.contains("corrupt") == true -> "A file failed verification. Retry to fetch it again."
        e is IOException -> "Connection lost"
        else -> "Download failed"
    }

    private companion object {
        const val TAG = "OfflineAreas"
        const val NO_SPACE = "The phone ran out of space. Free some up, then retry: the download carries on from where it stopped."
        const val LOW_SPACE = 32L * 1024 * 1024
        const val SERVER_RETRIES = 3
    }
}
