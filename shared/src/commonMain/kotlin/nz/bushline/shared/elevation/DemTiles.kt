package nz.bushline.shared.elevation

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** A release layer's `bushline.dem`: how a tile's RGB packs a height. Only `mapbox` packing is read. */
data class DemEncoding(val baseShift: Double, val interval: Double) {
    /** [rgb] is `R << 16 | G << 8 | B`. */
    fun height(rgb: Int): Double = baseShift + (rgb and 0xFFFFFF) * interval

    /** MapLibre's `mapbox` raster-dem encoding has these constants built in; any other values would draw wrong relief. */
    val drawableByMapLibre: Boolean get() = baseShift == -10000.0 && interval == 0.1

    companion object {
        fun of(layer: Layer): DemEncoding? {
            if (layer.kind != "raster" || layer.format !in setOf("webp", "png")) return null
            val dem = (layer.original["bushline"] as? JsonObject)?.get("dem") as? JsonObject ?: return null
            fun s(k: String) = (dem[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun n(k: String) = (dem[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            if (s("encoding") != "mapbox" || s("nodata") != "alpha0" || s("unit") != "metre") return null
            val shift = n("baseShift") ?: return null
            val step = n("interval") ?: return null
            if (!shift.isFinite() || !step.isFinite() || step <= 0) return null
            return DemEncoding(shift, step)
        }
    }
}

/** Heights of one square tile, row-major from the north-west; NaN where the tile has no data. */
class DemTile(val size: Int, private val heights: FloatArray) {
    init { require(size > 0 && heights.size == size * size) }
    fun at(column: Int, row: Int): Float = heights[row * size + column]
    val bytes: Int get() = heights.size * 4

    companion object {
        /**
         * [argb] as Android's `Bitmap.getPixels` returns it, unpremultiplied. Only fully opaque pixels
         * carry a height: alpha 0 is no data, and a partial alpha would mean the colour was blended.
         */
        fun decode(argb: IntArray, size: Int, encoding: DemEncoding): DemTile {
            require(argb.size == size * size)
            return DemTile(size, FloatArray(argb.size) { i ->
                val p = argb[i]
                if (p ushr 24 != 0xFF) Float.NaN else encoding.height(p).toFloat()
            })
        }
    }
}

/** What fetching one elevation tile gave. */
sealed interface DemFetch {
    data class Found(val tile: DemTile) : DemFetch
    /** The release has no tile here: sea, or outside coverage. Authoritative, so no coarser zoom is tried. */
    data object Empty : DemFetch
    /** Not installed and not reachable now (offline, or the request failed). A coarser zoom may still be on the phone. */
    data object Unavailable : DemFetch
}

fun interface DemTiles { fun fetch(z: Int, x: Int, y: Int): DemFetch }

enum class HeightDatumStatus { NZVD2016, UNVERIFIED }

/** Why a sample has no height. */
enum class DemGap { NO_DATA, NOT_ON_PHONE }

sealed interface DemPoint {
    data class Height(val metres: Double, val zoom: Int, val datum: HeightDatumStatus) : DemPoint
    data class Missing(val why: DemGap) : DemPoint
}

/**
 * Bilinear heights from Web Mercator Terrain-RGB tiles, at the finest zoom that is available. A
 * height is given only when every pixel with positive weight has data: a hole is never filled or
 * averaged across, and no height is invented from a neighbour.
 */
class DemSampler(
    private val index: CellIndex,
    private val tiles: DemTiles,
    private val zooms: IntProgression = index.layer.maxZoom downTo index.layer.cellZoom,
) {
    private val tileSize = index.layer.tileSize
    private val cells = index.cells.associateBy { it.x to it.y }
    private val datumOf = HashMap<Pair<Int, Int>, HeightDatumStatus>()
    private val verified = verifiedSources(index.layer)
    private val memo = HashMap<Long, DemFetch>()
    private val order = ArrayDeque<Long>()

    /** Ground size of one pixel at the finest zoom, at [latitude]. */
    fun pixelMetres(latitude: Double): Double =
        2 * PI * 6_378_137.0 * cos(latitude * PI / 180) / (tileSize.toDouble() * (1 shl zooms.first))

    fun sample(lat: Double, lon: Double): DemPoint {
        if (lat !in -85.0..85.0 || lon !in -180.0..180.0) return DemPoint.Missing(DemGap.NO_DATA)
        val mx = (lon + 180) / 360
        val my = (1 - ln(tan(PI / 4 + lat * PI / 360)) / PI) / 2
        val cz = index.layer.cellZoom
        val cell = cells[floor(mx * (1 shl cz)).toInt() to floor(my * (1 shl cz)).toInt()] ?: return DemPoint.Missing(DemGap.NO_DATA)
        val datum = datumOf.getOrPut(cell.x to cell.y) {
            if (cell.sourceIds.isNotEmpty() && cell.sourceIds.all { it in verified }) HeightDatumStatus.NZVD2016 else HeightDatumStatus.UNVERIFIED
        }
        for (z in zooms) {
            if (z < cell.archive.minZoom || z > cell.archive.maxZoom) continue
            val h = bilinear(z, mx, my) ?: continue
            return if (h.isNaN()) DemPoint.Missing(DemGap.NO_DATA) else DemPoint.Height(h, z, datum)
        }
        return DemPoint.Missing(DemGap.NOT_ON_PHONE)
    }

    /** Null when a needed tile is unavailable at [z]; NaN when a weighted pixel has no data. */
    private fun bilinear(z: Int, mx: Double, my: Double): Double? {
        val world = tileSize.toLong() shl z
        // Pixel centres sit at half-pixel offsets.
        val u = mx * world - 0.5
        val v = my * world - 0.5
        val c0 = floor(u).toLong(); val r0 = floor(v).toLong()
        val fx = u - c0; val fy = v - r0
        var sum = 0.0
        for (dr in 0..1) for (dc in 0..1) {
            val w = (if (dc == 0) 1 - fx else fx) * (if (dr == 0) 1 - fy else fy)
            if (w <= 0) continue
            val c = (c0 + dc).coerceIn(0, world - 1); val r = (r0 + dr).coerceIn(0, world - 1)
            val tile = when (val f = fetch(z, (c / tileSize).toInt(), (r / tileSize).toInt())) {
                is DemFetch.Found -> f.tile
                DemFetch.Empty -> return Double.NaN
                DemFetch.Unavailable -> return null
            }
            val h = tile.at((c % tileSize).toInt(), (r % tileSize).toInt())
            if (h.isNaN()) return Double.NaN
            sum += w * h
        }
        return sum
    }

    private fun fetch(z: Int, x: Int, y: Int): DemFetch {
        val key = (z.toLong() shl 58) or (x.toLong() shl 29) or y.toLong()
        memo[key]?.let { return it }
        val f = tiles.fetch(z, x, y)
        if (f is DemFetch.Found && f.tile.size != tileSize) return DemFetch.Unavailable
        // A small working set: the caller's tile store keeps the decoded tiles for longer.
        memo[key] = f; order.addLast(key)
        if (order.size > MEMO_TILES) memo.remove(order.removeFirst())
        return f
    }

    companion object {
        private const val MEMO_TILES = 8

        /** Sources whose metadata states NZVD2016 heights; anything else, including no statement, is unverified. */
        fun verifiedSources(layer: Layer): Set<String> {
            val list = (layer.original["bushline"] as? JsonObject)?.get("sources") as? kotlinx.serialization.json.JsonArray ?: return emptySet()
            return list.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                id.takeIf { (o["verticalDatum"] as? JsonPrimitive)?.contentOrNull == "NZVD2016" }
            }.toSet()
        }
    }
}
