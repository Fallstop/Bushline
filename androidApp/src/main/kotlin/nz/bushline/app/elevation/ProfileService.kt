package nz.bushline.app.elevation

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nz.bushline.app.tileapi.TileRuntime
import nz.bushline.shared.elevation.DemAlignment
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.elevation.DemGap
import nz.bushline.shared.elevation.DemProfile
import nz.bushline.shared.elevation.DemProfileResult
import nz.bushline.shared.elevation.DemProfiles
import nz.bushline.shared.elevation.DemSampler
import nz.bushline.shared.elevationpolicy.NationalDemPolicy
import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Tile
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

sealed interface ProfileState {
    data object Loading : ProfileState
    data object NoRelease : ProfileState
    data object NoElevation : ProfileState
    data object Unsupported : ProfileState
    data class Refused(val reason: String) : ProfileState
    data class Ready(val profile: DemProfile, val index: CellIndex) : ProfileState
}

/**
 * Terrain profiles from the release's elevation layer, built off the main thread one at a time.
 * Finished profiles are cached by release, layer index, policy, coordinate source and geometry. A
 * profile with tiles that could not be read (gaps, or a coarser stand-in) is not cached, so a later
 * look can fill it in. Both caches are dropped when the system asks for memory.
 */
class ProfileService(context: Context, private val tiles: TileRuntime) {
    private class Cached(val parts: List<List<LatLon>>, val profile: DemProfile)
    // About 29 bytes per sample across the profile's arrays, and about 40 per kept geometry point.
    private val results = object : LruCache<String, Cached>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Cached) = value.profile.size * 29 + value.parts.sumOf { it.size } * 40
    }
    private val lock = Mutex()
    private val fetching = Dispatchers.IO.limitedParallelism(6)
    @Volatile private var store: DemTileStore? = null

    init {
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java") override fun onLowMemory() = drop()
            override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) drop() }
        })
    }

    private fun drop() { results.evictAll(); store?.clear() }

    private fun today() = LocalDate.now(ZoneId.of("Pacific/Auckland")).let { PolicyDate(it.year, it.monthValue, it.dayOfMonth) }

    /** The whole profile of [line], if this phone has it without asking the network. */
    suspend fun here(line: List<LatLon>, source: SourceKind): DemProfile? =
        (profile(listOf(line), source, network = false) as? ProfileState.Ready)?.profile?.takeIf { it.complete }

    suspend fun profile(parts: List<List<LatLon>>, source: SourceKind, network: Boolean = true): ProfileState = withContext(Dispatchers.IO) {
        if (!tiles.loaded.value) return@withContext ProfileState.Loading
        val release = tiles.release.value ?: return@withContext ProfileState.NoRelease
        val live = release.indices.firstOrNull { it.layer.id == LAYER } ?: return@withContext ProfileState.NoElevation
        DemProfiles.refusal(parts, source, today())?.let { return@withContext ProfileState.Refused(it) }
        var first: List<Tile>? = null
        val index = tiles.openedAreas()?.profileIndex(live) {
            prefetchTiles(parts, live, DemTileStore.PREFETCH).also { first = it }
        } ?: live
        val encoding = DemEncoding.of(index.layer) ?: return@withContext ProfileState.Unsupported
        val key = listOf(index.layer.release, index.layer.index.blob.sha256, NationalDemPolicy.ID, NationalDemPolicy.VERSION, source,
            parts.size, parts.hashCode()).joinToString("/")
        fun cached() = results.get(key)?.takeIf { it.parts == parts }?.let { ProfileState.Ready(it.profile, index) }
        cached()?.let { return@withContext it }
        lock.withLock {
            cached()?.let { return@withLock it }
            val today = today()
            val s = store?.takeIf { it.layer == index.layer } ?: DemTileStore(tiles.http, tiles.renderOrigin, index, encoding).also { store = it }
            val from = if (network) s else s.here
            val started = SystemClock.elapsedRealtimeNanos()
            coroutineScope {
                val warm = if (index === live) first else null
                (warm?.take(s.capacity) ?: prefetchTiles(parts, index, s.capacity)).map { (z, x, y) -> async(fetching) { from.fetch(z, x, y) } }.awaitAll()
            }
            val fetched = SystemClock.elapsedRealtimeNanos()
            val built = DemProfiles.build(parts, DemSampler(index, from), DemAlignment(source, index.layer.release, index.layer.index.blob.sha256), today,
                check = { ensureActive() })
            when (built) {
                is DemProfileResult.Refused -> ProfileState.Refused(built.reason)
                is DemProfileResult.Ready -> {
                    val p = built.profile
                    Log.i(TAG, "Profile: %.1f km, %d samples, prefetch %.0f ms, sampling %.0f ms".format(p.length / 1000, p.size,
                        (fetched - started) / 1e6, (SystemClock.elapsedRealtimeNanos() - fetched) / 1e6))
                    if (!p.degraded && p.gaps.none { it.why == DemGap.NOT_ON_PHONE }) results.put(key, Cached(parts, p))
                    ProfileState.Ready(p, index)
                }
            }
        }
    }

    companion object {
        const val LAYER = "elevation"
        private const val TAG = "ProfileService"
    }
}

/** Visit the first cacheful in route order. Don't project the rest of a long
 * recording, queue cells outside coverage or prefetch across a track break. */
internal fun prefetchTiles(parts: List<List<LatLon>>, index: CellIndex, limit: Int): List<Tile> {
    if (limit <= 0) return emptyList()
    val z = index.layer.maxZoom
    val shift = z - index.layer.cellZoom
    val n = (1 shl z).toDouble()
    val out = ArrayList<Tile>(limit)
    var lastX = -1
    var lastY = -1
    fun add(lat: Double, lon: Double): Boolean {
        val x = floor((lon + 180) / 360 * n).toInt()
        val y = floor((1 - ln(tan(PI / 4 + lat * PI / 360)) / PI) / 2 * n).toInt()
        if (lastX == x && lastY == y) return false
        lastX = x
        lastY = y
        val cell = index.cellAt(x shr shift, y shr shift) ?: return false
        if (z !in cell.archive.minZoom..cell.archive.maxZoom || out.any { it.x == x && it.y == y }) return false
        out.add(Tile(z, x, y))
        return out.size == limit
    }
    for (part in parts) for (i in part.indices) {
        val b = part[i]
        if (i != 0) {
            val a = part[i - 1]
            val steps = (maxOf(kotlin.math.abs(b.lon - a.lon), kotlin.math.abs(b.lat - a.lat)) / (90.0 / n)).toInt()
            for (k in 1..steps) {
                val f = k.toDouble() / (steps + 1)
                if (add(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)) return out
            }
        }
        if (add(b.lat, b.lon)) return out
    }
    return out
}
