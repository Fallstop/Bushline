package nz.bushline.app.map

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.bushline.app.Perf
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import nz.bushline.app.tileapi.VerifiedRelease
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import java.io.File

/**
 * Builds and sets the map's style. Wiring the template to a release takes long enough to hold up the
 * first tiles of a launch, and it cannot start until the stored release has been read back, which
 * means hashing and parsing every cell index. So the last style built is kept and set at once; the
 * release's own style replaces it only if it differs.
 */
internal class StyleLoader(
    private val file: File, private val origin: String,
    /** A reinstall may change the template or how it is wired, so a kept style is only used by the build that wrote it. */
    stamp: () -> String, private val template: () -> String,
) {
    constructor(context: Context, origin: String, privateRoot: File) : this(
        File(File(privateRoot, "tile-api"), "style.json"), origin,
        { origin + "|" + context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime },
        { context.assets.open(AlidadeStyle.TEMPLATE_ASSET).bufferedReader().use { it.readText() } },
    )

    private val stamp by lazy(stamp)
    @Volatile private var onDisk: String? = null
    private var request: Request? = null

    private class Request(val wired: String, val loaded: CompletableDeferred<Style> = CompletableDeferred())

    /** True once a style has been given to the map. */
    val started get() = request != null

    /** A style before a basemap is chosen, and the JSON to give MapLibre for the basemap it was prepared for. */
    class Prepared(val wired: String, val json: String, val rasterFrom: Map<Basemap, Double>)
    private fun prepared(wired: String, basemap: Basemap, overlays: Overlays, zoom: Double) =
        Prepared(wired, AlidadeStyle.withVisibility(wired, basemap, overlays, zoom), AlidadeStyle.rasterFrom(wired))
    private var reading: Deferred<Prepared?>? = null

    /**
     * Reads the kept style while the map view is still starting. Each hop to another thread and back
     * waits behind a main thread that is busy drawing its first frames, so nothing is left to hop for
     * once the map is ready.
     */
    fun prefetch(scope: CoroutineScope, basemap: Basemap, overlays: Overlays, zoom: Double) {
        reading = scope.async(Dispatchers.Default) { stored()?.let { prepared(it, basemap, overlays, zoom) } }
    }

    /** The style kept by the last launch of this build, or null when there is none to trust. */
    suspend fun kept(): Prepared? = reading?.await()

    /** The style for [release], with the JSON for [basemap] at [zoom], in one hop off the main thread. */
    suspend fun wired(release: VerifiedRelease?, generation: Int, basemap: Basemap, overlays: Overlays, zoom: Double): Prepared = withContext(Dispatchers.Default) {
        Perf.span("style.wire") {
            // A reload generation only marks tiles as new; the next launch wants the plain URLs.
            val wired = AlidadeStyle.build(template(), release, origin, generation = generation).also { if (generation == 0) keep(it) }
            prepared(wired, basemap, overlays, zoom)
        }
    }

    /**
     * Sets [style] on the map and returns it loaded. The same style already set, or still loading for
     * a caller that was cancelled meanwhile, is not set again: that would blank the map. [starting]
     * runs just before a style is set, with the JSON given to MapLibre.
     */
    suspend fun load(m: MapLibreMap, style: Prepared, starting: (String) -> Unit): Style {
        request?.takeIf { it.wired == style.wired }?.let { return it.loaded.await() }
        val mine = Request(style.wired).also { request = it }
        starting(style.json)
        // A plain callback, not this coroutine's continuation: the load outlives a cancelled caller.
        m.setStyle(Style.Builder().fromJson(style.json)) { mine.loaded.complete(it) }
        return mine.loaded.await()
    }

    internal fun stored(): String? = runCatching {
        val text = file.takeIf { it.isFile }?.readText() ?: return null
        val style = text.substringAfter('\n', "").takeIf { text.substringBefore('\n') == stamp } ?: return null
        // The same guarantee a built style gets: nothing in it may reach outside the release.
        style.takeIf { AlidadeStyle.networkReferences(it, origin).isEmpty() }?.also { onDisk = it }
    }.onFailure { Log.w("StyleLoader", "Kept style unreadable", it) }.getOrNull()

    internal fun keep(wired: String) {
        if (wired == onDisk) return
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeText(stamp + "\n" + wired)
            check(temp.renameTo(file))
            onDisk = wired
        }.onFailure { Log.w("StyleLoader", "Style not kept", it) }
    }
}
