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

    /** `debug.bushline.areas`: `a` (default) rows with a picture of each area, `b` rows keyed to the map (where each area sits among them). */
    val areaPictures: Boolean by lazy { prop("debug.bushline.areas") != "b" }

    /** `debug.bushline.fill`: `a` (default) every piece adds its tone, `b` the group being fetched drawn as its grid. */
    val fillGrid: Boolean by lazy { prop("debug.bushline.fill") == "b" }
}
