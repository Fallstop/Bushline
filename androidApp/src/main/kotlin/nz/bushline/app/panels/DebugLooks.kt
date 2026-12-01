package nz.bushline.app.panels

import nz.bushline.app.BuildConfig

/**
 * Looks the owner is still choosing between, set with `adb shell setprop <name> <value>` and read once,
 * only in debug builds. Release builds get the default. The losing looks go, and these with them.
 */
object DebugLooks {
    private fun prop(name: String): String = if (!BuildConfig.DEBUG) "" else runCatching {
        ProcessBuilder("getprop", name).start().inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrDefault("")

    /** `debug.bushline.home`: `b` (default) paper islands, `a` the ruled strip. */
    val homeIslands: Boolean by lazy { prop("debug.bushline.home") != "a" }

    /** `debug.bushline.readings`: `a` (default) type only, `b` a gauge, `c` a readout panel. */
    val readings: Char by lazy { prop("debug.bushline.readings").firstOrNull()?.takeIf { it in "abc" } ?: 'a' }
}
