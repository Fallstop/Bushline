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
import nz.bushline.shared.tileapi.AreaPlanner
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
    private val records = AreaRecords(File(app.noBackupFilesDir, "tile-api/area-info"))
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val scheduler = AreaJobs(app)
    private val pieces = AreaFills(topoAreas.pins) { sha -> if (::areas.isInitialized) areas.store.partialFile(sha) else null }

    private lateinit var areas: AreaStore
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

    private val _state = MutableStateFlow(OfflineUi(configured = tiles.origin != null))
    val state: StateFlow<OfflineUi> = _state.asStateFlow()
    val draft = MutableStateFlow<AreaDraft?>(null)
    /** Each unfinished download as ground pieces and their durable bytes, for the map. */
    val fills get() = pieces.fills

    val quote: StateFlow<QuoteUi?> = combine(draft, tiles.release,
        state.map { Triple(it.installedHashes, it.areas.map { a -> a.name }, it.topoDiskBytes) }.distinctUntilChanged(), doc, topo.latest,
    ) { d, r, (hashes, names, _), docs, packs ->
        Quoting(d, r, hashes, names.toSet(), docs, packs)
    }.debounce(120).mapLatest { q -> withContext(Dispatchers.Default) { q.compute(state.value.usage?.let { it.usableBytes - it.safetyReserveBytes }, topoAreas::quote) } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    fun start() {
        scope.launch(worker) {
            while (tiles.areas == null) delay(50)
            areas = tiles.areas!!
            recs = records.load().toMutableMap()
            // Receipts whose record was lost (a discard racing completion, an unreadable file) stay visible and deletable.
            val found = read()
            AreaUiBuilder.orphans(found, recs.keys).forEach { put(it) }
            // A pending download with no record and nothing installed cannot be shown or resumed: reclaim it.
            (found.jobs.keys - found.installed.keys - recs.keys).forEach { areas.discard(it) }
            (topoAreas.pins.ids() - recs.keys).forEach { topoAreas.pins.remove(it) }
            settle()
            while (true) {
                run(commands.receive())
                while (true) run(commands.tryReceive().getOrNull() ?: break)
                settle()
            }
        }
        scope.launch { tiles.release.drop(1).collect { post { offers = offers(it) } } }
        scope.launch { topo.latest.drop(1).collect { post { offers = offers(tiles.release.value) } } }
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { topo.recheck(); post {} }
            override fun onLost(network: Network) { post {} }
        })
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

    private fun post(block: suspend () -> Unit) { commands.trySend(block) }
    private suspend fun run(block: suspend () -> Unit) = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
        Log.w(TAG, "Offline area command failed", e)
    }

    /**
     * Records the drafted area and queues it. [ring] is the one the shown size was quoted for, not a
     * newer frame. False when the draft was already confirmed, e.g. by a second tap as the page leaves.
     */
    fun confirm(name: String, selected: Set<String>, ring: List<nz.bushline.shared.tileapi.Point>): Boolean {
        if (draft.compareAndSet(draft.value ?: return false, null).not()) return false
        post { record(name, selected, ring) }
        return true
    }

    private fun record(name: String, selected: Set<String>, ring: List<nz.bushline.shared.tileapi.Point>) {
        val id = AreaRecords.newId(System.currentTimeMillis(), kotlin.random.Random.nextLong())
        val rec = AreaRecord(id, name.trim().ifEmpty { "Offline area" }, ring, selected, System.currentTimeMillis(), wanted = true)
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
    fun update(id: String) = post { recs[id]?.let { put(it.copy(wanted = true, updateRequested = true)) }; if (running == null) recs[id]?.let { prepare(it) } }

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
    fun attach(h: TransferHost) = post { host = h }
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

    private fun put(rec: AreaRecord) { records.save(rec); recs[rec.id] = rec }
    private fun forget(id: String) { records.delete(id); recs.remove(id); topoAreas.pins.remove(id) }
    private fun read() = StoreSnap.read(areas, ::decode, topoAreas.pins)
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
        _state.value = AreaUiBuilder.build(recs, snap, running, failures, notes, offers, networkUp(), tiles.origin != null, tiles.release.value?.release?.id) { rec, r ->
            val topoFacts = topoAreas.installed(snap.topo.areas[rec.id])
            quotes.getOrPut("${rec.id}/${r.manifest.revision}/${rec.layers.sorted()}/${topoFacts?.bytes}") {
                runCatching {
                    val q = AreaQuotes.quote(r.metadata.indices.filter { it.layer.id !in RETIRED_LAYERS }, rec.ring, rec.layers, previous = r.hashes)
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
            if (h == null) {
                val replace = nudge.also { nudge = false }
                val bytes = (snap.jobs[next.id]?.manifest?.totalUniqueBytes ?: 0) + (snap.topoPending(next.id)?.fetch ?: 0)
                if (!scheduler.ensure(bytes, replace)) {
                    notes[next.id] = "Android didn't start the download. Open Bushline to continue."
                    publish()
                }
                return
            }
            val work = prepare(next) ?: continue
            return start(next, work, h)
        }
        // Nothing can start: finish, rescheduling while areas still wait (for the release) so the job backs off.
        if (h != null) { host = null; h.finish(recs.values.any { it.wanted }) }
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
            else -> rec.updateRequested && release != null && installed.metadata.release.id != release.release.id
        }
        val names = packs.map { it.pointer.name }
        val needTopo = TOPO_LAYER in rec.layers && when {
            pins?.pending != null -> rec.updateRequested && packs.isNotEmpty() && pins.pending.packs != names
            pins?.installed == null -> true
            else -> rec.updateRequested && packs.isNotEmpty() && pins.installed.packs != names
        }
        if (!needStore && !needTopo && job == null && pins?.pending == null) { put(rec.copy(wanted = false, updateRequested = false)); return null }
        if ((needStore && release == null) || (needTopo && packs.isEmpty())) { notes[rec.id] = "Waiting for the map server"; return null }
        return try {
            if (needStore) {
                if (job != null) areas.discard(rec.id)
                val indices = release!!.indices.filter { it.layer.id in rec.layers && it.layer.id !in RETIRED_LAYERS }
                val plan = AreaPlanner.plan(indices, rec.ring, AreaQuotes.ALL_ZOOMS, snap.hashes, installed?.hashes.orEmpty())
                val revision = "${release.release.id.take(56)}.${rec.next}"
                put(rec.copy(next = rec.next + 1))
                try { areas.install(rec.id, revision, plan, release, check = { throw DownloadStopped(DownloadState.PAUSED) }) } catch (_: DownloadStopped) {}
            }
            if (needTopo) topoAreas.plan(rec.id, packs, rec.ring)
            // Only now is the update planned; a failure before this keeps it requested for Retry.
            recs[rec.id]?.let { put(it.copy(updateRequested = false)) }
            failures.remove(rec.id); notes.remove(rec.id)
            snap = read()
            Work(snap.jobs[rec.id]?.manifest, snap.topoPending(rec.id) != null).takeIf { it.manifest != null || it.topo }
        } catch (e: Exception) {
            Log.w(TAG, "Preparing ${rec.id} failed", e)
            failures[rec.id] = describe(e)
            recs[rec.id]?.let { put(it.copy(wanted = false)) }
            snap = read()
            null
        }
    }

    private fun start(rec: AreaRecord, work: Work, h: TransferHost) {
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
                h.progress(r.name, r.done, r.size)
                pieces.live(r)
                _state.update { s -> s.copy(areas = s.areas.map { a -> if (a.id == rec.id) a.copy(job = a.job?.copy(doneBytes = r.done)) else a }) }
            }
        }
        val order = work.manifest?.let { pieces.order(decode(rec.id, it).indices) }
        transfer = scope.launch(transferThread) {
            val result = runCatching {
                // Topo first: while the store job is unfinished the area reads as downloading, and it finishes last.
                if (work.topo) topoAreas.pins.fetch(rec.id, topo::range, { r.control.check() }, r::topoKept) { r.topoProgress(it); report() }
                work.manifest?.let { m ->
                    areas.store.installBlocking(m, { r.control.check() }, order) { p -> r.progress(p.sha256, p.durableBytes); report() }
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
            failure is DownloadStopped -> if (failure.state == DownloadState.CANCELLED) put(rec.copy(wanted = false))
            // A full disk also surfaces as an IOException; retrying that forever would hide the reason.
            failure is IOException && app.noBackupFilesDir.usableSpace < LOW_SPACE -> {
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
        decoded.getOrPut("$id/${m.revision}") { tiles.metadata.decode(m.sourceManifestJson.encodeToByteArray()) }

    private fun networkUp() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /** A proxy or server hiccup (5xx) or rate limit (429): the scheduler's backoff is the right answer. */
    private fun transientHttp(e: Throwable) = e.message?.let { m -> m.startsWith("Object HTTP 5") || m == "Object HTTP 429" } == true

    private fun describe(e: Throwable, update: Boolean = false): String = when {
        e.message == "Insufficient storage" -> NO_SPACE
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
