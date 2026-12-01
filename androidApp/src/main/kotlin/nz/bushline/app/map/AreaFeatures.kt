package nz.bushline.app.map

import nz.bushline.shared.offline.AreaFill
import nz.bushline.shared.tileapi.Point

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
        val out = StringBuilder(4096).append("""{"type":"FeatureCollection","features":[""")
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
        for (p in f.pieces) {
            // A cell part-way in shows the squares whose tiles are all in; other pieces add tone as bytes land.
            val parts = f.arrived[p.key]?.takeIf { f.fraction(p) < 1.0 }
            val o = (if (parts != null) 1.0 else f.fraction(p)) * f.weight(p) * TONE
            if (o > 0.001) feature(""""k":"fill","s":"$s","o":${num(o)}""", parts ?: p.shapes)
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
        (ring + ring.first()).forEachIndexed { i, p -> if (i > 0) out.append(','); out.append('[').append(num(p.lon)).append(',').append(num(p.lat)).append(']') }
        return out.append("]]")
    }

    private fun num(v: Double): String = "%.6f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
    private fun str(s: String) = buildString {
        append('"')
        s.forEach { c -> when { c == '"' || c == '\\' -> append('\\').append(c); c == '\n' -> append("\\n"); c < ' ' -> append(' '); else -> append(c) } }
        append('"')
    }
}
