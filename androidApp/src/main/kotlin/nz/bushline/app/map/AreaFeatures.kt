package nz.bushline.app.map

import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.tileapi.Point
import kotlin.math.abs
import kotlin.math.roundToInt

/** How an area reads on the map: its state, not its data. */
enum class AreaLook { Ready, Running, Queued, Waiting, Paused, Failed }

/** One area to draw: its ring, a label, and, while it downloads, its pieces. */
data class AreaShape(val id: String, val label: String, val ring: List<Point>, val look: AreaLook, val fill: AreaFill?, val chosen: Boolean = false)

/**
 * The GeoJSON [AreaOverlay] draws. Every feature has a kind `k`:
 * - `area`: the ring, with its state `s`, label `t` and calm tone `o`;
 * - `fill`: ground that has arrived, with opacity `o`;
 * - `cell`: an outline of a piece still to come ([grid] look only);
 * - `now`: the outline of the piece arriving.
 * Outlines are one Polygon feature each: on the emulator a MultiPolygon in a line layer drew nothing.
 */
object AreaFeatures {
    /** The tone of a finished download, before it settles to [CALM]. */
    const val TONE = 0.5
    const val CALM = 0.06

    fun build(areas: List<AreaShape>, grid: Boolean): String {
        // The common rectangular fill is about 200 characters. Reserve space
        // for completed pieces only, with a cap for large or heavily clipped
        // areas. Avoid repeatedly copying the GeoJSON as the buffer doubles.
        val complete = if (grid) 0L else areas.sumOf { a ->
            if (a.look == AreaLook.Ready) 0L else a.fill?.layers?.sumOf { it.complete.toLong() } ?: 0L
        }
        val capacity = (4096L + 224 * complete).coerceAtMost(512L * 1024).toInt()
        val out = StringBuilder(capacity).append("""{"type":"FeatureCollection","features":[""")
        var first = true
        fun feature(props: String, rings: List<List<Point>>) {
            if (rings.isEmpty()) return
            if (!first) out.append(',')
            first = false
            out.append("""{"type":"Feature","properties":{""").append(props).append("""},"geometry":""")
            if (rings.size == 1) polygon(out.append("""{"type":"Polygon","coordinates":"""), rings[0]).append('}')
            else {
                out.append("""{"type":"MultiPolygon","coordinates":[""")
                rings.forEachIndexed { i, r -> if (i > 0) out.append(','); polygon(out, r) }
                out.append("]}")
            }
            out.append('}')
        }
        for (a in areas) {
            val f = a.fill?.takeIf { a.look != AreaLook.Ready }
            val calm = if (a.look == AreaLook.Ready) CALM else 0.0
            feature(""""k":"area","id":${str(a.id)},"s":"${a.look.name.lowercase()}","t":${str(a.label)},"o":$calm,"c":${if (a.chosen) 1 else 0}""", listOf(a.ring))
            if (f != null) if (grid) gridFill(f, a.look, a.ring, ::feature) else toneFill(f, a.look, ::feature)
        }
        return out.append("]}").toString()
    }

    /** Every piece adds its share of the final tone as it lands: ground fills in steps, one per layer and level. */
    private fun toneFill(f: AreaFill, look: AreaLook, feature: (String, List<List<Point>>) -> Unit) {
        val s = look.name.lowercase()
        val paint = HashMap<String, String>()
        fun properties(opacity: Double) = """"k":"fill","s":"$s","o":${num(opacity)}"""
        for (p in f.pieces) {
            // A partial cell shows the completed squares at full tone.
            val progress = f.fraction(p)
            val parts = if (progress < 1.0) f.arrived[p.key] else null
            val fraction = if (parts == null) progress else 1.0
            if (fraction == 0.0) continue
            val opacity = fraction * f.weight(p) * TONE
            if (opacity <= 0.001) continue
            val props = if (fraction == 1.0) paint.getOrPut(p.layer) { properties(opacity) } else properties(opacity)
            feature(props, parts ?: p.shapes)
        }
        if (look == AreaLook.Running) f.current?.shapes?.forEach { feature(""""k":"now"""", listOf(it)) }
    }

    /**
     * The group being fetched (one layer's cells, or one Topo level) drawn as its grid, each cell filling as
     * it lands; groups already in sit under it as an even tone.
     */
    private fun gridFill(f: AreaFill, look: AreaLook, ring: List<Point>, feature: (String, List<List<Point>>) -> Unit) {
        val s = look.name.lowercase()
        val group = (f.current ?: return).group
        val finished = f.pieces.groupBy { it.group }.filter { (_, ps) -> ps.all { f.fraction(it) >= 1.0 } }
        val base = finished.values.sumOf { ps -> f.weight(ps.first()) } * TONE
        if (base > 0.001) feature(""""k":"fill","s":"$s","o":${num(base)}""", listOf(ring))
        for (p in f.pieces.filter { it.group == group }) {
            val parts = f.arrived[p.key]?.takeIf { f.fraction(p) < 1.0 }
            val o = (if (parts != null) 1.0 else f.fraction(p)) * 0.34
            if (o > 0.001) feature(""""k":"fill","s":"$s","o":${num(o)}""", parts ?: p.shapes)
            // The squares of a cell part-way in, so what is still to come shows as well as what is in.
            (f.grids[p.key]?.takeIf { parts != null } ?: p.shapes).forEach { feature(""""k":"cell"""", listOf(it)) }
        }
        if (look == AreaLook.Running) f.current?.shapes?.forEach { feature(""""k":"now"""", listOf(it)) }
    }

    private fun polygon(out: StringBuilder, ring: List<Point>): StringBuilder {
        out.append("[[")
        for (i in 0..ring.size) {
            if (i > 0) out.append(',')
            val p = if (i == ring.size) ring.first() else ring[i]
            out.append('[').decimal(p.lon).append(',').decimal(p.lat).append(']')
        }
        return out.append("]]")
    }

    // Polygon progress can repeat thousands of coordinates per update. Write six decimal
    // places straight into the GeoJSON buffer, without a Formatter or a String per vertex.
    private fun StringBuilder.decimal(value: Double): StringBuilder {
        val scaled = (abs(value) * 1_000_000).roundToInt()
        if (value < 0.0 && scaled > 0) append('-')
        append(scaled / 1_000_000)
        var rest = scaled % 1_000_000
        if (rest != 0) {
            append('.')
            var divisor = 100_000
            while (rest != 0) {
                append('0' + rest / divisor)
                rest %= divisor
                divisor /= 10
            }
        }
        return this
    }

    private fun num(v: Double): String = buildString { decimal(v) }
    private fun str(s: String) = buildString {
        append('"')
        s.forEach { c -> when { c == '"' || c == '\\' -> append('\\').append(c); c == '\n' -> append("\\n"); c < ' ' -> append(' '); else -> append(c) } }
        append('"')
    }
}
