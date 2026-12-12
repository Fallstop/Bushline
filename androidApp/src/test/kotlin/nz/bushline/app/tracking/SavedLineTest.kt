package nz.bushline.app.tracking

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import nz.bushline.app.map.AlidadeStyle
import nz.bushline.app.shell.LegText
import nz.bushline.shared.geo.Geodesy
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.Leg
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.LegRun
import nz.bushline.shared.plan.Pt
import nz.bushline.shared.plan.RecordedPoint
import nz.bushline.shared.plan.RecordingSummary
import nz.bushline.shared.plan.RunKind
import nz.bushline.shared.plan.SavedRoute
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.tracking.TrackSection
import nz.bushline.shared.tracking.TravelDirection
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class SavedLineTest {
    @Test fun nextPointUsesThisVisitThisPieceAndThisStretchThroughRecovery() {
        val a = Pt(-41.0, 173.0)
        val b = Pt(-41.01, 173.0)
        val c = Pt(-41.02, 173.0)
        val points = listOf(a, b, a, b, c, b)
        val legs = points.zipWithNext().mapIndexed { i, (from, to) ->
            Leg(if (i == 3) LegMode.STRAIGHT else LegMode.IMPORTED, listOf(from, to))
        }
        val names = listOf("Car park", "Bridge", "Loop end", "Return", "Other valley", "Bush edge")
        val route = SavedRoute("id", "Loop", points, legs, 1, 1, pointNames = names.indices.associateWith { names[it] })
        val first = SavedLine.route(route, null)!!.saved!!
        val def = TrackSection(first.whole!!).definition
        val step = Geodesy.distance(a.latLon, b.latLon)
        assertEquals(names.take(4), def.points.map { it.name })
        assertEquals("Bridge", def.nextPoint(0.0)?.name)
        assertEquals("Loop end", def.nextPoint(step)?.name)
        assertEquals("Return", def.nextPoint(2.7 * step)?.name)
        assertNull(def.nextPoint(def.endMetres))
        val cut = def.copy(startMetres = step / 2, endMetres = 2.5 * step)
        assertEquals("Bridge", cut.nextPoint(0.0)?.name)
        assertNull(cut.nextPoint(1.8 * step))
        val reverse = cut.copy(direction = TravelDirection.REVERSE)
        val record = SessionRecord(0, RecordKind.START, ClockReading("b", 1, 1), "id", reverse)
        val back = SessionCodec.decode(SessionCodec.encode(record)).section!!
        assertEquals("Loop end", back.nextPoint(0.0)?.name)
        assertEquals("Bridge", back.nextPoint(step)?.name)
        assertNull(back.nextPoint(1.8 * step))
        val geo = Json.parseToJsonElement(AlidadeStyle.sectionGeoJson(SectionChoice.strokes(back), back))
        val markers = geo.jsonObject.getValue("features").jsonArray.mapNotNull { it.jsonObject["properties"]?.jsonObject?.get("control") }
        assertEquals(listOf("\"Bridge\"", "\"Loop end\""), markers.map { it.toString() })
        val second = first.source.select(1).saved!!.whole!!
        assertEquals(names.takeLast(2), second.points.map { it.name })
        assertEquals("Other valley", second.copy(direction = TravelDirection.REVERSE).nextPoint(0.0)?.name)
        assertThrows(IllegalArgumentException::class.java) { TrackSection(back.copy(points = back.points.asReversed())) }
        assertThrows(IllegalArgumentException::class.java) { TrackSection(back.copy(points = listOf(back.points.last().copy(metres = step)))) }
    }

    @Test fun aNamedControlSurvivesSimplificationAndDensificationWithoutSplittingTheWarning() {
        val line = List(120_000) { Pt(-41.0, 173.0 + it / 1_000_000.0) }
        val start = Pt(-41.0, 172.0)
        val points = listOf(start, line.first(), line[43_219], line.last())
        val legs = listOf(listOf(start, line.first()), line.take(43_220), line.drop(43_219)).map { Leg(LegMode.STRAIGHT, it) }
        val route = SavedRoute("id", "Huge", points, legs, 1, 1, pointNames = mapOf(2 to "Lunch"))
        val def = TrackSection(SavedLine.route(route, null)!!.saved!!.whole!!).definition
        val stop = def.nextPoint(0.0)!!
        assertEquals("Lunch", stop.name)
        assertEquals(line[43_219].latLon, def.vertices[stop.vertex].point)
        assertTrue(stop.vertex > 1)
        assertTrue(def.vertices.zipWithNext().all { (a, b) -> Geodesy.distance(a.point, b.point) <= 20_000 })
        assertEquals(def.endMetres, def.marks.single().end, 0.0)
        val huge = route.copy(pointNames = mapOf(2 to "A".repeat(200_000)))
        val selection = SavedLine.route(huge, null)!!.saved!!
        assertTrue(selection.namesOmitted)
        assertTrue(selection.whole!!.points.isEmpty())
    }

    @Test fun trimReversesTheActualMarkedStretchesAndOtherPiecesStayUnmarked() {
        val points = List(7) { Pt(-41.0 - it * .005, 173.0) }
        val legs = listOf(
            Leg(LegMode.IMPORTED, points.take(4), runs = listOf(
                LegRun(0, RunKind.FOOT_TRACK.code, 550.0),
                LegRun(1, RunKind.OFF.code, 550.0),
                LegRun(2, RunKind.FOOT_TRACK.code, 550.0, closed = true),
            )),
            Leg(LegMode.STRAIGHT, points.subList(3, 5)),
            Leg(LegMode.IMPORTED, points.drop(4)),
        )
        val route = SavedRoute("id", "Imported", listOf(points[0], points[3], points[4], points[6]), legs, 1, 1)
        val first = SavedLine.route(route, null)!!.saved!!
        val def = first.whole!!
        val reverse = def.copy(startMetres = 620.0, endMetres = 1_500.0, direction = TravelDirection.REVERSE)
        val record = SessionRecord(0, RecordKind.START, ClockReading("t", 1, 1), "walk", TrackSection(reverse).definition)
        val restored = SessionCodec.decode(SessionCodec.encode(record)).section!!
        assertEquals(reverse, restored)
        val strokes = SectionChoice.strokes(restored)
        assertEquals(listOf(false, true), strokes.map { it.straight })
        assertEquals(listOf(true, false), strokes.map { it.closed })
        assertEquals(strokes.first().points.last(), strokes.last().points.first())
        assertEquals(SectionChoice.startPoint(restored), strokes.first().points.first())
        assertEquals(strokes.last().points.last(), SectionChoice.line(reverse).last())
        assertTrue(LegText.warning(restored)!!.contains("marked closed"))
        assertTrue(LegText.warning(restored)!!.contains("no track"))
        assertNull(LegText.warning(def.copy(endMetres = 400.0)))
        assertNull(LegText.warning(first.source.select(1).saved!!.whole!!))
        val json = AlidadeStyle.sectionGeoJson(strokes)
        assertTrue(json.contains("\"straight\":true"))
        assertTrue(json.contains("\"closed\":true"))
        assertEquals(4, Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray.size)
    }

    private fun walk(vararg lines: List<LatLon>) = RecordingSummary("id", "Walk", 1, 12_000, lines.map { run ->
        run.mapIndexed { i, p -> RecordedPoint(p, 1_000L * (i + 1), 6.0) }
    }, true)

    @Test fun reverseAndTrimASingleRunWithoutJoiningACaptureGap() {
        val a = listOf(LatLon(-41.0, 173.0), LatLon(-41.05, 173.0))
        val b = listOf(LatLon(-42.0, 173.0), LatLon(-42.01, 173.0), LatLon(-42.02, 173.0))
        val first = SavedLine.walk(walk(a, b), null)!!
        val second = first.saved!!.source.select(1, TravelDirection.REVERSE)
        val whole = second.saved!!.whole!!
        val selected = second.copy(startMetres = 150.0, endMetres = 1_500.0).applyTo(whole)
        assertEquals("walk:id", selected.routeId)
        assertEquals("part-2", selected.partId)
        assertEquals(1_350.0, TrackSection(selected).lengthMetres, 1e-6)
        val line = SectionChoice.line(selected)
        assertEquals(3, line.size)
        assertEquals(SectionChoice.startPoint(selected), line.first())
        assertEquals(1_500.0, Geodesy.distance(b.first(), line.first()), .01)
        assertEquals(150.0, Geodesy.distance(b.first(), line.last()), .01)
        val features = Json.parseToJsonElement(AlidadeStyle.sectionGeoJson(listOf(SectionChoice.Stroke(line)))).jsonObject.getValue("features").jsonArray
        assertEquals(3, features.size)
        assertTrue(features[1].toString().contains("Start"))
        assertTrue(features[1].toString().contains(line.first().lat.toString()))
        assertTrue(features[2].toString().contains("Finish"))
        assertTrue(features[2].toString().contains(line.last().lat.toString()))
    }

    @Test fun splitAndClipAcrossTheDateLineOnTheShortSide() {
        val line = listOf(LatLon(-42.0, 179.6), LatLon(-42.0, -179.6))
        val whole = SavedLine.walk(walk(line), null)!!.saved!!.whole!!
        assertTrue(whole.vertices.size > 2)
        assertTrue(whole.vertices.all { abs(it.longitude) >= 179.6 })
        assertEquals(66_100.0, TrackSection(whole).lengthMetres, 100.0)
        val mid = whole.endMetres * 0.5
        val trimmed = whole.copy(startMetres = mid - 50, endMetres = mid + 50)
        assertTrue(SectionChoice.line(trimmed).all { abs(it.lon) > 179.99 })
        assertEquals(SectionChoice.line(trimmed).first(), SectionChoice.startPoint(trimmed))
    }

    @Test fun everyPointOfALongRecordingIsKeptForMatching() {
        val points = List(100_000) { LatLon(-41.0 + .000002 * it, 173.7 + .000031 * (it % 2)) }
        val whole = SavedLine.walk(walk(points), null)!!.saved!!.whole!!
        assertEquals(points, whole.vertices.map { it.point })
        assertEquals(nz.bushline.shared.geo.Polyline.length(points), TrackSection(whole).lengthMetres, 0.0)
    }

    @Test fun cachedDrawingClipsASimplifiedLineUsingTheOriginalDistancesAndWarningBoundaries() {
        val line = List(20_000) { LatLon(-41.0 + .000002 * it, 173.7) }
        val def = SavedLine.walk(walk(line), null)!!.saved!!.whole!!
        val drawing = SectionChoice.Drawing(def)
        assertEquals(2, drawing.strokes(def).single().points.size)
        val marked = def.copy(marks = listOf(
            nz.bushline.shared.tracking.SectionMark(1050.0, 1800.0, straight = true, closed = false),
            nz.bushline.shared.tracking.SectionMark(1800.0, 2260.0, straight = false, closed = true),
        ))
        for (direction in TravelDirection.entries) {
            val preview = marked.copy(startMetres = 908.75, endMetres = 2584.25, direction = direction)
            val strokes = drawing.strokes(preview)
            assertEquals(4, strokes.size)
            assertTrue(strokes.all { it.points.size == 2 })
            for ((a, b) in strokes.zipWithNext()) assertEquals(a.points.last(), b.points.first())
            val actual = SectionChoice.line(preview)
            assertEquals(actual.first(), strokes.first().points.first())
            assertEquals(actual.last(), strokes.last().points.last())
            val closed = strokes.single { it.closed }.points
            assertEquals(460.0, Geodesy.distance(closed.first(), closed.last()), .001)
        }
    }

    @Test fun rejectUntrackableRunsWithoutStartingTheServiceOrJoiningOtherRuns() {
        val a = LatLon(-41.0, 173.0)
        val b = LatLon(-42.0, 178.0)
        assertNull(SavedLine.walk(walk(listOf(a), listOf(b, b)), a))
        val polar = listOf(LatLon(85.1, 0.0), LatLon(85.2, 0.0))
        val zigzag = List(5_000) { if (it % 2 == 0) a else b }
        val first = SavedLine.walk(walk(polar, zigzag, listOf(a, b)), null)!!.saved!!
        assertNull(first.whole)
        assertNull(first.source.select(1).saved!!.whole)
        assertNotNull(first.source.select(2).saved!!.whole)
    }

    @Test fun loopHasOneCombinedMapMarkerAndWorksInBothDirections() {
        val points = listOf(LatLon(-41.0, 173.0), LatLon(-41.01, 173.0), LatLon(-41.0, 173.01))
        val def = SavedLine.walk(walk(points + points.first()), null)!!.saved!!.whole!!
        for (direction in TravelDirection.entries) {
            val line = SectionChoice.line(def.copy(direction = direction))
            assertEquals(if (direction == TravelDirection.FORWARD) points[1] else points[2], line[1])
            val json = AlidadeStyle.sectionGeoJson(listOf(SectionChoice.Stroke(line)))
            assertTrue(json.contains("Start & finish"))
            assertEquals(2, Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray.size)
        }
    }
}
