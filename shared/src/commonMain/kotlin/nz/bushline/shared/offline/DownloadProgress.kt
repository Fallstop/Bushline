package nz.bushline.shared.offline

import nz.bushline.shared.tileapi.Point
import kotlin.math.ceil

/** One layer of a download: durable bytes against its total, and whole pieces in. */
data class LayerProgress(val layer: String, val done: Long, val total: Long, val pieces: Int, val complete: Int) {
    val finished get() = complete == pieces
    val fraction get() = if (total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0) else if (finished) 1.0 else 0.0
}

/**
 * A download's pieces, in the order they are fetched, with the durable bytes of each ([done], keyed by
 * [Piece.key]). Only durable bytes count, so a piece can step back after a crash. [arrived] holds, for a
 * cell archive part-way in, the parts of the ring whose tiles are all durable already.
 */
class AreaFill(
    val pieces: List<Piece>, val done: Map<String, Long>,
    val arrived: Map<String, List<List<Point>>> = emptyMap(),
    /** Every square of those cells, arrived or not. */
    val grids: Map<String, List<List<Point>>> = emptyMap(),
) {
    fun fraction(p: Piece): Double {
        val d = done[p.key] ?: return 0.0
        return if (p.bytes <= 0) 1.0 else (d.toDouble() / p.bytes).coerceIn(0.0, 1.0)
    }

    /** The first piece not yet whole: the one arriving while the download runs. */
    val current: Piece? by lazy { pieces.firstOrNull { fraction(it) < 1.0 } }

    private class Totals {
        val groups = HashSet<String>()
        var bytes = 0L
        var durable = 0L
        var pieces = 0
        var complete = 0
    }

    // The overlay asks for a weight per piece. Count each layer and level
    // once per snapshot, without building lists of all the pieces again.
    private val totals by lazy {
        val layers = linkedMapOf<String, Totals>()
        for (p in pieces) {
            val layer = layers.getOrPut(p.layer) { Totals() }
            layer.groups += p.group
            layer.bytes += p.bytes
            layer.pieces++
            val saved = done[p.key] ?: continue
            if (saved >= p.bytes || p.bytes == 0L) layer.complete++
            layer.durable += saved.coerceIn(0L, p.bytes)
        }
        layers
    }

    val layers: List<LayerProgress> by lazy {
        totals.map { (name, t) -> LayerProgress(name, t.durable, t.bytes, t.pieces, t.complete) }
    }

    /**
     * How much of the area's final tone one piece adds when whole. Each layer gets an equal share of a point's
     * tone, split between its overlapping groups (overview and cells, or Topo levels), so ground fills in even
     * steps however many levels a layer has.
     */
    fun weight(p: Piece): Double {
        val layers = totals
        return 1.0 / (layers.size.coerceAtLeast(1) * (layers[p.layer]?.groups?.size ?: 1))
    }

    companion object {
        val EMPTY = AreaFill(emptyList(), emptyMap())
    }
}

/**
 * Time left, only once it is measured and steady: the rate over the last [window] of durable progress,
 * shown when the predicted finishing moments of the last [settle] agree to within a fifth of what is left
 * (and at least [slack]). Progress stepping back, or [reset], starts again.
 */
class TimeLeft(
    private val window: Long = 30_000_000_000L,
    private val minSpan: Long = 12_000_000_000L,
    private val settle: Long = 8_000_000_000L,
    private val slack: Long = 10_000_000_000L,
) {
    private val samples = ArrayDeque<Pair<Long, Long>>()
    private val finishes = ArrayDeque<Pair<Long, Long>>()

    fun reset() { samples.clear(); finishes.clear() }

    /** Seconds left at [now] (nanoseconds, monotonic) with [done] of [total] durable, or null until steady. */
    fun sample(now: Long, done: Long, total: Long): Long? {
        if (samples.isNotEmpty() && (done < samples.last().second || now < samples.last().first)) reset()
        if (samples.isEmpty() || samples.last().second != done || now - samples.last().first >= 1_000_000_000L) samples.addLast(now to done)
        while (samples.size > 2 && now - samples[1].first >= window) samples.removeFirst()
        val (t0, d0) = samples.first()
        val span = now - t0
        if (total in 1..done) return 0
        if (span < minSpan || done <= d0) { finishes.clear(); return null }
        val rate = (done - d0).toDouble() / span
        val left = ((total - done) / rate).toLong()
        finishes.addLast(now to now + left)
        while (finishes.size > 1 && now - finishes.first().first > settle) finishes.removeFirst()
        if (now - finishes.first().first < settle * 3 / 4) return null
        val spread = finishes.maxOf { it.second } - finishes.minOf { it.second }
        return if (spread <= maxOf(slack, left / 5)) left / 1_000_000_000L else null
    }

    companion object {
        /** "40 s left", "4 min left", "1 h 20 min left": rounded up, so it never promises less than it measured. */
        fun text(seconds: Long): String = when {
            seconds < 60 -> "${(ceil(seconds / 10.0) * 10).toLong().coerceAtLeast(10)} s left"
            seconds < 3600 -> "${ceil(seconds / 60.0).toLong()} min left"
            seconds < 36_000 -> {
                val m = (ceil(seconds / 300.0) * 5).toLong()
                if (m % 60 == 0L) "${m / 60} h left" else "${m / 60} h ${m % 60} min left"
            }
            else -> "${ceil(seconds / 3600.0).toLong()} h left"
        }
    }
}
