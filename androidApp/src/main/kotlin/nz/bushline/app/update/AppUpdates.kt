package nz.bushline.app.update

import kotlinx.coroutines.flow.StateFlow

/** A release of the app: what is asked for, and what must come back. */
data class AppRelease(
    val version: String, val build: Int, val code: Int,
    val url: String, val bytes: Long, val sha256: String,
    /** Its page, with the release notes. */
    val page: String,
) {
    val name get() = "$version ($build)"
}

enum class UpdateProblem { Check, Download, Space, File, Signature, Install }

sealed interface UpdatePhase {
    data object Idle : UpdatePhase
    data object Checking : UpdatePhase
    data class Downloading(val done: Long) : UpdatePhase
    /** Whole, and checked to be a newer Bushline by the same maker. */
    data object Ready : UpdatePhase
    data object Installing : UpdatePhase
}

data class UpdateUi(
    val automatic: Boolean = true,
    /** Newer than this app, or null. */
    val release: AppRelease? = null,
    /** When GitHub last answered, by the phone's clock. */
    val checkedAt: Long? = null,
    val phase: UpdatePhase = UpdatePhase.Idle,
    val problem: UpdateProblem? = null,
)

/**
 * The app updating itself from GitHub's releases. Only builds for GitHub have it: `appUpdates` comes from
 * src/updates there, and from src/noUpdates, where it is null, in those for the app stores (docs/stores.md).
 */
interface AppUpdates {
    val state: StateFlow<UpdateUi>
    fun start()
    fun setAutomatic(on: Boolean)
    fun check()
    /** On whatever network there is: the user has seen the size. */
    fun download()
    fun stop()
    /** Android asks the user, then ends this process. Does nothing during a walk. */
    fun install()
}
