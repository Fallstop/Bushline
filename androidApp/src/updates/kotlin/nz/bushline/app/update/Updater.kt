package nz.bushline.app.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.bushline.app.download.WaitingForUnmetered
import nz.bushline.app.tileapi.NetStatus
import java.io.File
import java.io.IOException

/** What outlives the process. */
internal interface UpdateMemory {
    var automatic: Boolean
    var checkedAt: Long?
    var release: AppRelease?
    /** The release that the user was told of, by its code. */
    var announced: Int
    /** The release that turned out not to be one that can go over this app: it is not fetched again unasked. */
    var refused: Int
}

/** What Android does for an update. All of it is called off the main thread. */
internal interface UpdateInstaller {
    /** Why this file cannot go over this app, or null. */
    fun problem(file: File, release: AppRelease): UpdateProblem?
    /** Hands the file to Android, which asks the user. */
    fun install(file: File)
}

/**
 * Looks for a newer release once a day while the app is in use, and fetches it where that costs nothing. Installing
 * ends the app, so that is only ever done when the user says so, and not during a walk.
 * Its functions are called on [scope]'s thread, the main one.
 */
internal class Updater(
    private val current: Int,
    private val memory: UpdateMemory,
    private val releases: GitHubReleases,
    private val files: UpdateFiles,
    private val installer: UpdateInstaller,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val net: Flow<NetStatus>,
    private val walking: () -> Boolean,
    private val announce: (AppRelease) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String, Exception?) -> Unit = { _, _ -> },
) : AppUpdates {
    private val ui = MutableStateFlow(UpdateUi())
    override val state = ui.asStateFlow()
    @Volatile private var network = NetStatus(online = false)
    private var job: Job? = null
    private var opened = false
    private var triedAt: Long? = null

    override fun start() {
        scope.launch {
            val (automatic, checkedAt, release) = withContext(io) { Triple(memory.automatic, memory.checkedAt, memory.release?.takeIf { it.code > current }) }
            val whole = withContext(io) { files.prune(release); release != null && files.kept(release) != null }
            ui.value = UpdateUi(automatic, release, checkedAt, if (whole) UpdatePhase.Ready else UpdatePhase.Idle)
            opened = true
            net.collect { network = it; proceed() }
        }
    }

    /** Whatever is due now. Asked when the app comes to the front and when the network changes. */
    fun proceed() {
        val s = ui.value
        if (!opened || job?.isActive == true || !s.automatic || !network.reachable) return
        when {
            due(s.checkedAt, DAY) && due(triedAt, RETRY) -> work { look(asked = false) }
            s.release != null && s.phase == UpdatePhase.Idle && network.unmetered && memory.refused != s.release.code -> work { fetch(s.release, asked = false) }
        }
    }

    /** True as well when the clock was set back since. */
    private fun due(last: Long?, every: Long) = last == null || now() - last !in 0 until every

    override fun setAutomatic(on: Boolean) {
        memory.automatic = on
        ui.update { it.copy(automatic = on) }
        proceed()
    }

    override fun check() { if (opened && job?.isActive != true) work { look(asked = true) } }

    override fun download() {
        val release = ui.value.release ?: return
        if (ui.value.phase == UpdatePhase.Idle && job?.isActive != true) work { fetch(release, asked = true) }
    }

    override fun stop() { if (ui.value.phase is UpdatePhase.Downloading) job?.cancel() }

    override fun install() {
        val release = ui.value.release ?: return
        if (ui.value.phase != UpdatePhase.Ready || job?.isActive == true || walking()) return
        work {
            ui.update { it.copy(phase = UpdatePhase.Installing, problem = null) }
            val file = withContext(io) { files.kept(release) }
            if (file == null) return@work ui.update { it.copy(phase = UpdatePhase.Idle, problem = UpdateProblem.File) }
            val problem = try {
                withContext(io) { installer.install(file) }
                null
            } catch (e: IOException) {
                log("Cannot hand over the update", e)
                if (e is UpdateFiles.NoSpace) UpdateProblem.Space else UpdateProblem.Install
            }
            // Android's question may be left unanswered, so the button stays.
            ui.update { it.copy(phase = UpdatePhase.Ready, problem = problem) }
        }
    }

    /** Android's answer, unless it was yes: that ends this process. */
    fun notInstalled(problem: UpdateProblem?) = ui.update { it.copy(problem = problem) }

    private fun work(block: suspend () -> Unit) {
        job = scope.launch { block() }
    }

    private suspend fun look(asked: Boolean) {
        val before = ui.value
        triedAt = now()
        ui.update { it.copy(phase = UpdatePhase.Checking, problem = null) }
        val found = try {
            withContext(io) { releases.latest() }
        } catch (e: IOException) {
            log("Cannot look for an update", e)
            return ui.update { it.copy(phase = before.phase, problem = if (asked) UpdateProblem.Check else before.problem) }
        }
        val release = found.takeIf { it.code > current }
        withContext(io) { memory.release = release; memory.checkedAt = now(); if (release != before.release) files.prune(release) }
        ui.update { it.copy(release = release, checkedAt = now(), phase = if (release == before.release) before.phase else UpdatePhase.Idle) }
        if (release != null && ui.value.phase == UpdatePhase.Idle && ui.value.automatic && network.unmetered && memory.refused != release.code) fetch(release, asked = false)
    }

    private suspend fun fetch(release: AppRelease, asked: Boolean) {
        ui.update { it.copy(phase = UpdatePhase.Downloading(0), problem = null) }
        try {
            val problem = withContext(io) {
                var told = -STEP
                val file = files.download(release) { done ->
                    ensureActive()
                    if (!asked && !network.unmetered) throw WaitingForUnmetered()
                    if (done - told >= STEP) { told = done; ui.update { it.copy(phase = UpdatePhase.Downloading(done)) } }
                }
                installer.problem(file, release)?.also { files.prune(null); memory.refused = release.code }
            }
            ui.update { it.copy(phase = if (problem == null) UpdatePhase.Ready else UpdatePhase.Idle, problem = problem) }
            if (problem == null && !asked && memory.announced != release.code) { memory.announced = release.code; announce(release) }
        } catch (cancelled: CancellationException) {
            ui.update { it.copy(phase = UpdatePhase.Idle) }
            throw cancelled
        } catch (e: IOException) {
            log("Cannot fetch the update", e)
            if (e is UpdateFiles.Damaged) memory.refused = release.code
            ui.update { it.copy(phase = UpdatePhase.Idle, problem = when (e) {
                is UpdateFiles.Damaged -> UpdateProblem.File
                is UpdateFiles.NoSpace -> UpdateProblem.Space
                else -> UpdateProblem.Download.takeIf { asked }
            }) }
        }
    }

    private companion object {
        const val DAY = 24 * 60 * 60_000L
        const val RETRY = 15 * 60_000L
        const val STEP = 256L shl 10
    }
}
