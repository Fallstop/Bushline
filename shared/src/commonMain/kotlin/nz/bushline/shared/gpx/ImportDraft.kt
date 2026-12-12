package nz.bushline.shared.gpx

import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.search.searchKey
import nz.bushline.shared.plan.Exchange
import nz.bushline.shared.plan.ImportedFrom
import nz.bushline.shared.plan.segmentKey
import nz.bushline.shared.plan.importedKeys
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
        internal val keys = line.segments.mapIndexed { i, s -> segmentKey(s, line.runs[i].orEmpty()) }
        internal val key = searchKey(name)
        val length: Double = line.segments.sumOf { s ->
            var distance = 0.0
            var previous = s.first().latLon
            for (i in 1 until s.size) {
                val next = s[i].latLon
                distance += Geodesy.distance(previous, next)
                previous = next
            }
            distance
        }
        val heights: Heights? = Heights.of(line.segments.asSequence().flatten().asIterable())
        val start: Long? = line.segments.firstNotNullOfOrNull { s -> s.firstNotNullOfOrNull { it.t } }
        val end: Long? = line.segments.asReversed().firstNotNullOfOrNull { s -> s.asReversed().firstNotNullOfOrNull { it.t } }
    }

    class PlaceItem(val index: Int, val file: Int, val point: GpxWaypoint, val name: String) {
        internal val key = searchKey(name)
        /** A numbered point exported with a route belongs to that route. */
        val routePoint: Boolean = point.type.equals(Exchange.ROUTE_POINT, ignoreCase = true)
    }

    data class Heights(val min: Double, val max: Double, val known: Int, val of: Int) {
        companion object {
            fun of(points: Iterable<Pt>): Heights? {
                var min = Double.POSITIVE_INFINITY
                var max = Double.NEGATIVE_INFINITY
                var known = 0
                var total = 0
                for (p in points) {
                    total++
                    val e = p.ele ?: continue
                    min = minOf(min, e)
                    max = maxOf(max, e)
                    known++
                }
                return if (known == 0) null else Heights(min, max, known, total)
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
        val known = existing.routes.flatMapTo(mutableSetOf()) { r -> r.archive?.importedKeys ?: r.legs.importedKeys() }
        val byName = existing.places.groupBy { it.name }
        return Choice(
            lines = lines.filter { item -> item.keys.all { it in known } }.map { it.index }.toSet(),
            places = places.filter { p -> byName[p.name].orEmpty().any { Geodesy.distance(it.at.latLon, p.point.at.latLon) < 1.0 } }.map { it.index }.toSet(),
        )
    }

    /** The typed name, else the single kept line's own name, else the file's. */
    fun name(c: Choice): String = c.name.trim().takeIf { c.named && it.isNotEmpty() }
        ?: lines.singleOrNull { it.index in c.lines }?.takeIf { c.lines.size == 1 }?.name
        ?: suggestedName

    fun summary(c: Choice): Summary {
        val kept = lines.filter { it.index in c.lines }
        val heights = kept.mapNotNull { it.heights }
        return Summary(
            tracks = kept.count { it.line.kind == GpxLine.Kind.TRACK },
            routes = kept.count { it.line.kind == GpxLine.Kind.ROUTE },
            places = c.places.size,
            length = kept.sumOf { it.length },
            heights = if (heights.isEmpty()) null else Heights(
                heights.minOf { it.min }, heights.maxOf { it.max }, heights.sumOf { it.known }, kept.sumOf { it.line.pointCount },
            ),
            start = kept.mapNotNull { it.start }.minOrNull(),
            end = kept.mapNotNull { it.end }.maxOrNull(),
        )
    }

    /** One saved route when there is a single kept line or [Choice.join]; otherwise one per line. */
    fun savesOneRoute(c: Choice): Boolean = c.lines.size == 1 || (c.join && c.lines.size > 1)

    private val box = BoundingBox.around((lines.asSequence().flatMap { it.line.segments }.flatten().map { it.latLon } +
        places.asSequence().map { it.point.at.latLon }).asIterable())

    fun bounds(): BoundingBox? = box

    /** Indices stay in source order so changing the filter never changes a selection. */
    fun filter(places: Boolean, query: String): List<Int> {
        val key = searchKey(query)
        return if (places) this.places.indices.filter { key in this.places[it].key }
        else lines.indices.filter { key in lines[it].key }
    }

    fun build(c: Choice, now: Long, newId: () -> String): Saved {
        val kept = lines.filter { it.index in c.lines }
        val name = name(c)
        fun save(title: String, items: List<LineItem>): SavedRoute {
            val parts = ImportedLegs()
            for (item in items) {
                val file = read.first { it.first == item.file }.second
                val controls = if (file.creator == "Bushline" && file.lines.size == 1)
                    file.waypoints.filter { it.type == Exchange.ROUTE_POINT }
                else emptyList()
                parts.append(item.line.segments, item.line.runs, controls)
            }
            return SavedRoute(newId(), title, parts.ends, parts.legs, now, now,
                imported = origin(items.map { it.file }, now), pointNames = parts.names)
        }
        val routes = when {
            kept.isEmpty() -> emptyList()
            savesOneRoute(c) -> listOf(save(name, kept))
            else -> kept.map { save(it.name, listOf(it)) }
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
         * where the last ended, a straight spacer records the gap. It is never drawn or measured. Waypoints are the leg ends.
         */
        fun route(id: String, name: String, segments: List<List<Pt>>, from: ImportedFrom, now: Long): SavedRoute {
            val parts = ImportedLegs()
            parts.append(segments, emptyMap(), emptyList())
            return SavedRoute(id, name, parts.ends, parts.legs, now, now, imported = from)
        }

        private fun stem(file: String?) = file?.substringAfterLast('/')?.let { n -> if (n.lowercase().endsWith(".gpx")) n.dropLast(4) else n }?.trim()?.ifEmpty { null }
    }
}
