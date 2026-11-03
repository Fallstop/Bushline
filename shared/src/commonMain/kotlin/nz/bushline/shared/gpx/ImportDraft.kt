package nz.bushline.shared.gpx

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.Polyline
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LibraryFile
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.SavedPlace
import nz.bushline.shared.plan.SavedRoute

data class ReceivedGpx(val name: String?, val bytes: Long, val result: GpxResult)

/**
 * What an import becomes. Tracks and routes become Routes whose legs are the file's own lines,
 * marked imported; waypoints become Places. A timed track stays a Route that keeps its times: a
 * Walk is a journal of Bushline's own sensors, and nothing in a GPX file can honestly be one.
 */
class ImportDraft(val files: List<ReceivedGpx>) {
    class LineItem(val index: Int, val file: Int, val line: GpxLine, val name: String) {
        val length: Double = line.segments.sumOf { s -> Polyline.length(s.map { it.latLon }) }
        val heights: Heights? = Heights.of(line.segments.flatten())
        val start: Long? = line.segments.firstNotNullOfOrNull { s -> s.firstNotNullOfOrNull { it.t } }
        val end: Long? = line.segments.asReversed().firstNotNullOfOrNull { s -> s.asReversed().firstNotNullOfOrNull { it.t } }
    }

    class PlaceItem(val index: Int, val file: Int, val point: GpxWaypoint, val name: String) {
        /** A numbered point of a route Bushline exported; it belongs to that route, not to your places. */
        val routePoint: Boolean = point.type.equals(Exchange.ROUTE_POINT, ignoreCase = true)
    }

    data class Heights(val min: Double, val max: Double, val known: Int, val of: Int) {
        companion object {
            fun of(points: List<Pt>): Heights? {
                val e = points.mapNotNull { it.ele }.ifEmpty { return null }
                return Heights(e.min(), e.max(), e.size, points.size)
            }
        }
    }

    /**
     * What the person has chosen to keep. [join] makes one route of every kept line, in file order.
     * [name] is only used once [named], i.e. typed; until then the name follows what is kept.
     */
    data class Choice(val lines: Set<Int>, val places: Set<Int>, val join: Boolean = false, val name: String = "", val named: Boolean = false)

    data class Saved(val routes: List<SavedRoute>, val places: List<SavedPlace>)

    data class Summary(val tracks: Int, val routes: Int, val places: Int, val length: Double, val heights: Heights?, val start: Long?, val end: Long?) {
        val lines: Int get() = tracks + routes
        val empty: Boolean get() = lines == 0 && places == 0
    }

    val read: List<Pair<Int, GpxFile>> = files.mapIndexedNotNull { i, f -> (f.result as? GpxResult.Read)?.let { i to it.file } }
    val failed: List<Pair<ReceivedGpx, GpxProblem>> = files.mapNotNull { f -> (f.result as? GpxResult.Failed)?.let { f to it.problem } }

    val lines: List<LineItem> = buildList {
        read.forEach { (fi, f) ->
            f.lines.forEachIndexed { li, l ->
                val fallback = (f.name ?: stem(files[fi].name))?.let { if (f.lines.size > 1) "$it ${li + 1}" else it }
                add(LineItem(size, fi, l, l.name ?: fallback ?: if (l.kind == GpxLine.Kind.TRACK) "Imported track" else "Imported route"))
            }
        }
    }

    val places: List<PlaceItem> = buildList {
        read.forEach { (fi, f) -> f.waypoints.forEachIndexed { wi, w -> add(PlaceItem(size, fi, w, w.name ?: "Waypoint ${wi + 1}")) } }
    }

    val leftOut: LeftOut = read.map { it.second.leftOut }.fold(LeftOut()) { a, b ->
        LeftOut(a.badCoordinates + b.badCoordinates, a.zeroZero + b.zeroZero, a.shortSegments + b.shortSegments, a.emptyLines + b.emptyLines)
    }

    val creators: List<String> = read.mapNotNull { it.second.creator }.distinct()

    /** The name a single kept line, or the whole import joined, is saved under unless changed. */
    val suggestedName: String = lines.singleOrNull()?.name
        ?: read.firstOrNull()?.let { (fi, f) -> f.name ?: stem(files[fi].name) }
        ?: "Imported GPX"

    /** Everything, except what is already in Yours and the numbered points of an exported route. */
    fun initial(existing: LibraryFile): Choice {
        val saved = alreadySaved(existing)
        return Choice(
            lines = lines.map { it.index }.toSet() - saved.lines,
            places = places.filterNot { it.routePoint }.map { it.index }.toSet() - saved.places,
        )
    }

    /** Lines whose every segment is an imported leg in Yours, and places of the same name within 1 m. */
    fun alreadySaved(existing: LibraryFile): Choice {
        val known = existing.routes.flatMap { r -> r.legs.filter { it.mode == LegMode.IMPORTED }.map { signature(it.points) } }.toSet()
        val byName = existing.places.groupBy { it.name }
        return Choice(
            lines = lines.filter { item -> item.line.segments.all { signature(it) in known } }.map { it.index }.toSet(),
            places = places.filter { p -> byName[p.name].orEmpty().any { Geodesy.distance(it.at.latLon, p.point.at.latLon) < 1.0 } }.map { it.index }.toSet(),
        )
    }

    /** The typed name, else the single kept line's own name, else the file's. */
    fun name(c: Choice): String = c.name.trim().takeIf { c.named && it.isNotEmpty() }
        ?: lines.singleOrNull { it.index in c.lines }?.takeIf { c.lines.size == 1 }?.name
        ?: suggestedName

    fun summary(c: Choice): Summary {
        val kept = lines.filter { it.index in c.lines }
        val pts = kept.flatMap { it.line.segments.flatten() }
        return Summary(
            tracks = kept.count { it.line.kind == GpxLine.Kind.TRACK },
            routes = kept.count { it.line.kind == GpxLine.Kind.ROUTE },
            places = c.places.size,
            length = kept.sumOf { it.length },
            heights = Heights.of(pts),
            start = kept.mapNotNull { it.start }.minOrNull(),
            end = kept.mapNotNull { it.end }.maxOrNull(),
        )
    }

    /** One saved route when there is a single kept line or [Choice.join]; otherwise one per line. */
    fun savesOneRoute(c: Choice): Boolean = c.lines.size == 1 || (c.join && c.lines.size > 1)

    fun bounds(): BoundingBox? = BoundingBox.around(lines.flatMap { l -> l.line.segments.flatten().map { it.latLon } } + places.map { it.point.at.latLon })

    fun build(c: Choice, now: Long, newId: () -> String): Saved {
        val kept = lines.filter { it.index in c.lines }
        val name = name(c)
        val routes = when {
            kept.isEmpty() -> emptyList()
            savesOneRoute(c) -> listOf(route(newId(), name, kept.flatMap { it.line.segments }, origin(kept.map { it.file }, now), now))
            else -> kept.map { route(newId(), it.name, it.line.segments, origin(listOf(it.file), now), now) }
        }
        val keptPlaces = places.filter { it.index in c.places }
        return Saved(routes, keptPlaces.map { SavedPlace(newId(), it.name, it.point.at, it.point.desc.orEmpty(), now) })
    }

    private fun origin(fileIdx: List<Int>, now: Long): ImportedFrom {
        val names = fileIdx.distinct().mapNotNull { files[it].name }
        val made = fileIdx.distinct().mapNotNull { i -> read.firstOrNull { it.first == i }?.second?.creator }.distinct()
        return ImportedFrom(names.joinToString(", ").ifEmpty { null }, made.joinToString(", ").ifEmpty { null }, now)
    }

    companion object {
        /**
         * Legs for [segments] as given: each is one imported leg, and where one segment doesn't start
         * where the last ended, a straight leg (drawn dashed) spans the gap. Waypoints are the leg ends.
         */
        fun route(id: String, name: String, segments: List<List<Pt>>, from: ImportedFrom, now: Long): SavedRoute {
            val legs = mutableListOf<Leg>()
            val ends = mutableListOf<Pt>()
            for (seg in segments) {
                val last = legs.lastOrNull()?.points?.last()
                if (last == null) ends += flat(seg.first())
                else if (last.lat != seg.first().lat || last.lon != seg.first().lon) {
                    legs += Leg(LegMode.STRAIGHT, listOf(last, seg.first()))
                    ends += flat(seg.first())
                }
                legs += Leg(LegMode.IMPORTED, seg)
                ends += flat(seg.last())
            }
            return SavedRoute(id, name, ends, legs, now, now, imported = from)
        }

        private fun flat(p: Pt) = Pt(p.lat, p.lon)
        private fun signature(s: List<Pt>) = listOf(s.size.toDouble(), s.first().lat, s.first().lon, s.last().lat, s.last().lon)
        private fun stem(file: String?) = file?.substringAfterLast('/')?.let { n -> if (n.lowercase().endsWith(".gpx")) n.dropLast(4) else n }?.trim()?.ifEmpty { null }
    }
}
