package nz.bushline.app.map

import nz.bushline.shared.geo.LatLon

/**
 * Freeze a prefix every BLOCK fixes. Typically MapLibre receives only a short tail, even
 * after a full day. The tail overlaps the prefix by one point, in its own run, so there
 * is neither a missing step nor an invented connection across a pause.
 */
internal class TrailOverlay(
    val prefixSize: Int = 0,
    val earlier: String = AlidadeStyle.EMPTY,
    val recent: String = AlidadeStyle.EMPTY,
) {
    fun extend(runs: List<List<LatLon>>, count: Int): TrailOverlay {
        if (count < 2) return EMPTY
        val prefix = (count - 1) / BLOCK * BLOCK
        val frozen = when (prefix) {
            0 -> AlidadeStyle.EMPTY
            prefixSize -> earlier
            else -> {
                var left = prefix
                val parts = buildList {
                    for (i in runs.indices) {
                        val part = runs[i]
                        val n = minOf(part.size, left)
                        if (n >= 2) add(part.subList(0, n))
                        left -= n
                        if (left == 0) break
                    }
                }
                UserOverlays.shownGeoJson(parts, walk = true)
            }
        }
        var remaining = count - maxOf(0, prefix - 1)
        val tail = mutableListOf<List<LatLon>>()
        for (i in runs.indices.reversed()) {
            val part = runs[i]
            val n = minOf(remaining, part.size)
            if (n >= 2) tail.add(part.subList(part.size - n, part.size))
            remaining -= n
            if (remaining == 0) break
        }
        return TrailOverlay(prefix, frozen, UserOverlays.shownGeoJson(tail.asReversed(), walk = true))
    }

    companion object {
        const val BLOCK = 256
        val EMPTY = TrailOverlay()
    }
}
