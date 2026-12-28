package nz.bushline.app.watch

import nz.bushline.app.doc.DocGuide
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.shell.isCampsite
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.geo.NztmPoint
import nz.bushline.shared.watch.WatchLine
import nz.bushline.shared.watch.WatchRoute
import nz.bushline.shared.watch.WatchSpot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Huts, campsites and shelters by a line: those that DOC has, and from the names of the watch's own map those it has not. */
class WatchStays(
    /** Waits a moment for what this phone is still reading. */
    private val doc: suspend () -> DocSnapshot?,
    private val guide: () -> DocGuide?,
    /** The names on a tile of the watch's map, as they stand at its end, or null if they are not on this phone. */
    private val names: (TileKey) -> ByteArray?,
) {
    /** [whole] unless some of it was not on this phone. */
    class Near(val spots: List<WatchSpot>, val whole: Boolean)

    suspend fun near(way: List<LatLon>): Near {
        val doc = doc()
        val guide = guide()
        val known = doc?.stops?.along(listOf(way), WatchLine.REACH_M * 1.01).orEmpty().map { (hut) ->
            val closed = hut.userStatus?.trim()?.uppercase() in setOf("CLSD", "CLOSED")
            val alert = guide?.alerts(hut.id)?.alerts?.isNotEmpty() == true
            WatchSpot(
                if (doc!!.isCampsite(hut)) WatchRoute.CAMPSITE else WatchRoute.HUT, id(hut.id), WatchWords.plain(guide?.ref(hut.id)?.name ?: hut.name),
                Nztm.forward(hut.position), (if (closed) WatchRoute.IS_CLOSED else 0) or if (alert) WatchRoute.HAS_ALERT else 0,
            )
        }
        val ids = known.mapTo(HashSet()) { it.id }
        val labels = tiles(way).map { it to names(it) }
        return Near(known + labels.flatMap { (at, bytes) -> bytes?.let { read(at, it) }.orEmpty() }.filter { ids.add(it.id) },
            doc != null && guide != null && labels.none { (_, bytes) -> bytes == null })
    }

    /** The tiles within reach of the line. */
    private fun tiles(way: List<LatLon>): Set<TileKey> {
        val points = way.map(Nztm::forward)
        val out = LinkedHashSet<TileKey>()
        fun add(at: NztmPoint) {
            for (x in tile(at.easting - WatchLine.REACH_M)..tile(at.easting + WatchLine.REACH_M))
                for (y in tile(TOP - at.northing - WatchLine.REACH_M)..tile(TOP - at.northing + WatchLine.REACH_M)) out += TileKey(LEVEL, x, y)
        }
        points.firstOrNull()?.let(::add)
        for ((a, b) in points.zipWithNext()) {
            // So close together that nothing within reach of the line between two of them is off the tiles of both.
            val steps = ceil(maxOf(abs(b.easting - a.easting), abs(b.northing - a.northing)) / (WatchLine.REACH_M / 2)).toInt()
            for (i in 1..steps) add(NztmPoint(a.easting + (b.easting - a.easting) * i / steps, a.northing + (b.northing - a.northing) * i / steps))
        }
        return out
    }

    /** The labels of a map tile (pebble/docs/formats.md, "Map block"), as far as they are places to stay. */
    private fun read(at: TileKey, labels: ByteArray): List<WatchSpot> {
        val from = ByteBuffer.wrap(labels).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<WatchSpot>()
        fun u8() = from.get().toInt() and 0xff
        while (from.hasRemaining()) {
            val x = u8()
            val y = u8()
            val kind = u8()
            if (kind and HAS_HEIGHT != 0) from.getShort()
            val id = if (kind and HAS_ID != 0) from.getInt().toLong() and 0xffffffffL else 0L
            val name = ByteArray(u8()).also(from::get).decodeToString()
            if (id != 0L && kind and 0xf in STAYS)
                out += WatchSpot(kind and 0xf, id, name, NztmPoint((at.x * SIDE + x + 0.5) * MPP, TOP - (at.y * SIDE + y + 0.5) * MPP))
        }
        return out
    }

    companion object {
        /** Eight metres to the pixel: the closest level but one, with the names of all shelters and nearly all huts. */
        private const val LEVEL = 1
        private const val MPP = 4 shl LEVEL
        private const val SIDE = 128
        private const val TOP = 8_192_000.0
        private const val HAS_HEIGHT = 0x10
        private const val HAS_ID = 0x20
        private val STAYS = setOf(WatchRoute.HUT, WatchRoute.CAMPSITE, WatchRoute.SHELTER)

        private fun tile(metres: Double) = floor(metres / (SIDE * MPP)).toInt()

        /** What the watch knows a place by: pebble/docs/formats.md, "Place id". */
        fun id(feature: String): Long = CRC32().apply { update(feature.toByteArray()) }.value
    }
}
