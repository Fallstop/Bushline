package nz.bushline.app.elevation

import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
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
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

sealed interface ProfileState {
    data object Loading : ProfileState
    data object NoElevation : ProfileState
    data class Refused(val reason: String) : ProfileState
    data class Ready(val profile: DemProfile, val index: CellIndex) : ProfileState
}

/**
 * Terrain profiles from the release's elevation layer, built off the main thread one at a time.
 * Finished profiles are cached by release, layer index, policy, coordinate source and geometry; a
 * profile missing tiles that are not on this phone is not cached, so a later look can fill it in.
 */
class ProfileService(private val tiles: TileRuntime) {
    private val results = LruCache<String, DemProfile>(16)
    private val lock = Mutex()
    @Volatile private var store: DemTileStore? = null

    suspend fun profile(parts: List<List<LatLon>>, source: SourceKind): ProfileState = withContext(Dispatchers.IO) {
        val release = tiles.release.value ?: return@withContext ProfileState.NoElevation
        val index = release.indices.firstOrNull { it.layer.id == LAYER } ?: return@withContext ProfileState.NoElevation
        val encoding = DemEncoding.of(index.layer) ?: return@withContext ProfileState.NoElevation
        val key = listOf(index.layer.release, index.layer.index.blob.sha256, NationalDemPolicy.ID, NationalDemPolicy.VERSION, source,
            parts.size, parts.hashCode()).joinToString("/")
        results.get(key)?.let { return@withContext ProfileState.Ready(it, index) }
        lock.withLock {
            results.get(key)?.let { return@withLock ProfileState.Ready(it, index) }
            val s = store?.takeIf { it.layer == index.layer } ?: DemTileStore(tiles.http, tiles.renderOrigin, index.layer, encoding).also { store = it }
            val started = SystemClock.elapsedRealtimeNanos()
            s.prefetch(tilesAlong(parts, index))
            val fetched = SystemClock.elapsedRealtimeNanos()
            val today = LocalDate.now(ZoneId.of("Pacific/Auckland")).let { PolicyDate(it.year, it.monthValue, it.dayOfMonth) }
            val built = DemProfiles.build(parts, DemSampler(index, s), DemAlignment(source, index.layer.release, index.layer.index.blob.sha256), today,
                check = { ensureActive() })
            when (built) {
                is DemProfileResult.Refused -> ProfileState.Refused(built.reason)
                is DemProfileResult.Ready -> {
                    val p = built.profile
                    Log.i(TAG, "Profile: %.1f km, %d samples, prefetch %.0f ms, sampling %.0f ms".format(p.length / 1000, p.size,
                        (fetched - started) / 1e6, (SystemClock.elapsedRealtimeNanos() - fetched) / 1e6))
                    if (p.gaps.none { it.why == DemGap.NOT_ON_PHONE }) results.put(key, p)
                    ProfileState.Ready(p, index)
                }
            }
        }
    }

    /** Finest-zoom tiles under the line, in order, stepping a quarter tile at a time. */
    private fun tilesAlong(parts: List<List<LatLon>>, index: CellIndex): List<Triple<Int, Int, Int>> {
        val z = index.layer.maxZoom
        val n = (1 shl z).toDouble()
        val out = LinkedHashSet<Triple<Int, Int, Int>>()
        fun add(p: LatLon) {
            val x = (p.lon + 180) / 360 * n
            val y = (1 - ln(tan(PI / 4 + p.lat * PI / 360)) / PI) / 2 * n
            out += Triple(z, floor(x).toInt(), floor(y).toInt())
        }
        for (part in parts) for (i in part.indices) {
            add(part[i])
            if (i == 0) continue
            val a = part[i - 1]; val b = part[i]
            val steps = (maxOf(kotlin.math.abs(b.lon - a.lon), kotlin.math.abs(b.lat - a.lat)) / (90.0 / n)).toInt()
            for (k in 1..steps) add(LatLon(a.lat + (b.lat - a.lat) * k / (steps + 1), a.lon + (b.lon - a.lon) * k / (steps + 1)))
        }
        return out.toList()
    }

    companion object {
        const val LAYER = "elevation"
        private const val TAG = "ProfileService"
    }
}
