package nz.bushline.app.sample

import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.LineGraph
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RoutePlanner
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.plan.Snappable
import nz.bushline.shared.plan.UserLayer
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.GapReason
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import java.io.File

/**
 * A believable library for reviews and screenshots, in debug builds only. Everything is named
 * "(sample)" and has an id starting [PREFIX], so it is never mistaken for, or mixed up with, the
 * user's own things, and can be removed again in one go.
 */
object SampleLibrary {
    const val PREFIX = "sample-"
    const val NOTE = "Sample data seeded for review and screenshots; not a real record."
    private const val DAY = 86_400_000L

    private class Plan(val id: String, val name: String, val daysAgo: Int, val points: List<LatLon>)

    // Waypoints are DOC hut and campsite positions from the 2026-11-03 snapshot, plus a few road ends.
    private val plans = listOf(
        Plan("anchorage-bark-bay", "Anchorage to Bark Bay (sample)", 2, listOf(
            LatLon(-40.956914, 173.057667), LatLon(-40.947607, 173.045849), LatLon(-40.916098, 173.048581))),
        Plan("routeburn", "Routeburn Shelter to Lake Mackenzie (sample)", 9, listOf(
            LatLon(-44.7183, 168.2768), LatLon(-44.725591, 168.215352), LatLon(-44.725967, 168.199355), LatLon(-44.767635, 168.173548))),
        Plan("powell", "Holdsworth to Powell Hut (sample)", 16, listOf(LatLon(-40.906668, 175.480164), LatLon(-40.884841, 175.424207))),
        Plan("tongariro", "Tongariro Alpine Crossing (sample)", 30, listOf(
            LatLon(-39.144674, 175.596689), LatLon(-39.1316, 175.6420), LatLon(-39.0960, 175.6545))),
    )

    /** Routes over the DOC graph when there is one; waypoints off every track keep straight, dashed legs. */
    fun routes(graph: LineGraph?, now: Long, candidates: (LatLon, Double) -> List<Snappable>): List<SavedRoute> = plans.map { p ->
        val points = p.points.map { at -> graph?.let { RoutePlanner.nearest(at, candidates(at, 400.0), 400.0)?.point } ?: at }
        val legs = points.zipWithNext().map { (a, b) -> RoutePlanner.leg(a, b, graph, true) { at -> candidates(at, RoutePlanner.SNAP_METRES) } }
        val at = now - p.daysAgo * DAY
        SavedRoute(PREFIX + p.id, p.name, points.map(Pt::of), legs, at, at)
    }

    fun places(now: Long): List<SavedPlace> = listOf(
        Triple("te-pukatea", "Te Pukatea Bay swim stop (sample)", LatLon(-40.95325, 173.06405)),
        Triple("harris-saddle", "Lunch rock, Harris Saddle (sample)", LatLon(-44.7425, 168.1937)),
        Triple("mangatepopo", "Mangatepopo car park (sample)", LatLon(-39.1446, 175.5806)),
        Triple("powell-tank", "Water tank, Powell Hut (sample)", LatLon(-40.88497, 175.42431)),
    ).mapIndexed { i, (id, name, at) -> SavedPlace(PREFIX + id, name, Pt.of(at), NOTE, now - (i * 5 + 1) * DAY) }

    /** One tile layer that points nowhere (".invalid" never resolves) and one pinned picture; both start hidden. */
    fun layers(imageFile: String?): List<UserLayer> = listOfNotNull(
        imageFile?.let {
            UserLayer(PREFIX + "board", "Anchorage sign board (sample)", UserLayer.Kind.IMAGE, file = it, opacity = 0.7f, visible = false,
                corners = listOf(Pt(-40.9505, 173.0505), Pt(-40.9505, 173.0655), Pt(-40.9615, 173.0655), Pt(-40.9615, 173.0505)))
        },
        UserLayer(PREFIX + "tiles", "Club hut map tiles (sample)", UserLayer.Kind.TILES, url = "https://tiles.example.invalid/{z}/{x}/{y}.png", visible = false),
    )

    fun merge(f: LibraryFile, routes: List<SavedRoute>, places: List<SavedPlace>, layers: List<UserLayer>): LibraryFile =
        clear(f).let { base -> base.copy(routes = base.routes + routes, places = base.places + places, layers = base.layers + layers) }

    fun clear(f: LibraryFile): LibraryFile = f.copy(
        routes = f.routes.filterNot { it.id.startsWith(PREFIX) },
        places = f.places.filterNot { it.id.startsWith(PREFIX) },
        layers = f.layers.filterNot { it.id.startsWith(PREFIX) },
    )

    /** Two walks along the first and third routes, the second with a lost-fix gap, as finished journals. */
    fun writeWalks(dir: File, routes: List<SavedRoute>, now: Long) {
        listOf(Triple(0, 3, false), Triple(2, 17, true)).forEach { (index, daysAgo, gap) ->
            val r = routes.getOrNull(index) ?: return@forEach
            val id = PREFIX + "walk-" + r.id.removePrefix(PREFIX)
            writeWalk(File(dir, "$id.btrack"), id, r.line, now - daysAgo * DAY + 8 * 3_600_000L, gap)
            File(dir, "$id.title").writeText(r.name.removeSuffix(" (sample)") + ", walked (sample)")
        }
    }

    fun clearWalks(dir: File) {
        val files = nz.bushline.app.library.RecordingFiles(dir)
        dir.listFiles { f -> f.name.startsWith(PREFIX) }?.forEach {
            if (it.extension == "btrack") files.forget(it.nameWithoutExtension)
            it.delete()
        }
        File(dir, "index").delete() // Only succeeds when no personal indexes remain.
    }

    private fun writeWalk(file: File, id: String, line: List<LatLon>, start: Long, gap: Boolean) {
        file.delete()
        val fixes = resample(line, 20.0)
        SessionJournal(file, JournalBatch()).use { j ->
            var seq = 0L
            fun clock(ms: Long) = ClockReading("sample-boot", (ms - start + 1) * 1_000_000L, ms)
            fun add(kind: RecordKind, ms: Long, fix: PositionFix? = null, reason: GapReason? = null) =
                j.append(SessionRecord(seq++, kind, clock(ms), id, fix = fix, gap = reason), durable = false)
            add(RecordKind.START, start)
            var t = start
            fixes.forEachIndexed { i, p ->
                if (i > 0) t += (Geodesy.distance(fixes[i - 1], p) / 1.15 * 1000).toLong()
                if (gap && i == fixes.size / 2) add(RecordKind.GAP, t, reason = GapReason.LOST_FIX)
                if (gap && i in fixes.size / 2 until fixes.size / 2 + 8) return@forEachIndexed
                add(RecordKind.FIX, t, PositionFix(p.lat, p.lon, clock(t), "sample", isMock = true, horizontalAccuracyMetres = 4.0 + (i % 5)))
            }
            add(RecordKind.STOP, t + 1_000)
            j.flush()
        }
    }

    /** Points every [step] metres along [line], so a walk looks like fixes rather than a ruled line. */
    fun resample(line: List<LatLon>, step: Double): List<LatLon> {
        if (line.size < 2) return line
        val out = mutableListOf(line.first())
        var carry = 0.0
        for ((a, b) in line.zipWithNext()) {
            val d = Geodesy.distance(a, b)
            var s = step - carry
            while (s <= d) {
                val f = s / d
                out += LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
                s += step
            }
            carry = d - (s - step)
        }
        if (out.last() != line.last()) out += line.last()
        return out
    }
}
