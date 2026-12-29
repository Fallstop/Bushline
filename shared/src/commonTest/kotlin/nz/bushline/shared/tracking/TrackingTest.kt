package nz.bushline.shared.tracking

import kotlin.test.*
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

class TrackingTest {
    private val origin = LatLon(-41.0, 173.0)
    private val plane = LocalProjection(origin)
    private fun vertex(east: Double, north: Double = 0.0, height: Height? = null): TrackVertex {
        val p = plane.unproject(LocalPoint(east, north))
        return TrackVertex(p.lat, p.lon, height)
    }
    private fun fix(east: Double, north: Double = 0.0, seconds: Long = 10, accuracy: Double? = 3.0): PositionFix {
        val p = plane.unproject(LocalPoint(east, north))
        return PositionFix(p.lat, p.lon, ClockReading("boot", seconds * 1_000_000_000, 1700000000000 + seconds * 1000),
            "gps", false, accuracy)
    }
    private fun section(vertices: List<TrackVertex>, direction: TravelDirection = TravelDirection.FORWARD) =
        TrackSection(SectionDefinition("route", "rev", "part", vertices, 0.0,
            Polyline.length(vertices.map { it.point }), direction))

    @Test fun recordingJumpBudgetIncludesTimeAndBothAccuracyRadii() {
        val first = fix(0.0, seconds = 1, accuracy = 4.0)
        val policy = FixPolicy()
        assertFalse(policy.jump(first, fix(69.9, seconds = 5, accuracy = 6.0)))
        assertTrue(policy.jump(first, fix(70.1, seconds = 5, accuracy = 6.0)))
        assertFalse(policy.jump(first, fix(70.1, seconds = 6, accuracy = 6.0)))
    }

    @Test fun denseLineHasOneNearestPointEvenAcrossBlocksAndDuplicateRuns() {
        val line = buildList {
            for (i in 0..270) {
                add(vertex(i * 5.0))
                if (i == 64 || i == 192) repeat(99) { add(last()) }
            }
        }
        for (boundary in listOf(320.0, 640.0, 960.0)) {
            for (offset in listOf(-2.5, 0.0, 2.5)) {
                val input = fix(boundary + offset, 3.0, accuracy = 25.0)
                val result = SectionProgress(section(line)).update(input, input.time)
                assertEquals(ProjectionStatus.MATCHED, result.status)
                assertEquals(boundary + offset, result.candidates.single().originalDistanceMetres, 0.01)
            }
        }
    }

    @Test fun neighbouringSwitchbackBlocksAreBothConsideredUntilOneIsClippedOut() {
        val out = (0..200).map { vertex(it * 5.0) }
        val back = (200 downTo 0).map { vertex(it * 5.0, 8.0) }
        val both = section(out + back, TravelDirection.REVERSE)
        val f = fix(373.0, 4.0, accuracy = 6.0)
        val ambiguous = SectionProgress(both).update(f, f.time)
        assertEquals(ProjectionStatus.AMBIGUOUS, ambiguous.status)
        assertEquals(2, ambiguous.candidates.size)
        val clipped = TrackSection(both.definition.copy(startMetres = 252.5, endMetres = 877.5))
        val accepted = assertNotNull(SectionProgress(clipped).update(f, f.time).accepted)
        assertEquals(504.5, accepted.sectionTravelledMetres, 0.01)
        assertEquals(120.5, accepted.remainingMetres, 0.01)
    }

    @Test fun offRouteSearchRefinesTheClosestBoxToTheClosestSegment() {
        // The first box contains the fix, though the U-shaped line in it stays 300 m away.
        val line = buildList {
            for (i in 0..16) add(vertex(-300.0, 300.0 - i * 37.5))
            for (i in 1..32) add(vertex(-300.0 + i * 18.75, -300.0))
            for (i in 1..16) add(vertex(300.0, -300.0 + i * 37.5))
            add(vertex(300.0, 80.0))
            add(vertex(-300.0, 80.0))
        }
        val f = fix(0.0)
        val result = SectionProgress(section(line)).update(f, f.time)
        assertEquals(ProjectionStatus.OFF_ROUTE, result.status)
        assertEquals(65, result.candidates.single().segmentIndex)
        assertEquals(80.0, result.candidates.single().crossTrackMetres, 0.01)
    }

    @Test fun searchIncludesASectionOnTheOtherSideOfTheDateLine() {
        val projection = LocalProjection(LatLon(-43.0, 179.9999))
        val line = (-180..180).map {
            val p = projection.unproject(LocalPoint(it * 3.0, 0.0))
            TrackVertex(p.lat, p.lon)
        }
        for (east in listOf(-110.5, 6.0, 9.0, 388.0)) {
            val p = projection.unproject(LocalPoint(east, 1.0))
            val f = fix(0.0).copy(latitude = p.lat, longitude = p.lon)
            val result = SectionProgress(section(line)).update(f, f.time)
            assertEquals(ProjectionStatus.MATCHED, result.status)
            assertEquals(east + 540.0, result.candidates.single().originalDistanceMetres, 0.01)
        }
    }

    @Test fun localProjectionRoundTripAcrossAntimeridian() {
        val projection = LocalProjection(LatLon(-41.0, 179.999))
        val p = LatLon(-40.999, -179.999)
        val local = projection.project(p)
        assertTrue(local.east in 150.0..180.0)
        val back = projection.unproject(local)
        assertEquals(p.lat, back.lat, 1e-9)
        assertEquals(p.lon, back.lon, 1e-9)
        val vertices = listOf(TrackVertex(-41.0, 179.999), TrackVertex(-41.0, -179.999))
        val input = PositionFix(-41.0, 180.0, fix(0.0).time, "gps", false, 2.0)
        val result = SectionProgress(section(vertices)).update(input, input.time)
        assertEquals(ProjectionStatus.MATCHED, result.status)
        assertEquals(0.5, result.accepted!!.segmentFraction, 0.001)
    }

    @Test fun rejectsBadStaleFutureAndOtherBootFixes() {
        val f = fix(0.0)
        val policy = FixPolicy()
        assertEquals(FixRejection.MISSING_ACCURACY, policy.reject(f.copy(horizontalAccuracyMetres = null), f.time))
        assertEquals(FixRejection.POOR_ACCURACY, policy.reject(f.copy(horizontalAccuracyMetres = 100.0), f.time))
        assertEquals(FixRejection.INVALID, policy.reject(f.copy(latitude = Double.NaN), f.time))
        assertEquals(FixRejection.MOCK, policy.reject(f.copy(isMock = true), f.time))
        assertEquals(FixRejection.STALE, policy.reject(f, f.time.copy(elapsedNanos = 50_000_000_001)))
        assertEquals(FixRejection.FUTURE, policy.reject(f, f.time.copy(elapsedNanos = 1)))
        assertEquals(FixRejection.OTHER_BOOT, policy.reject(f, f.time.copy(bootId = "new")))
        assertEquals(FixRejection.OUT_OF_ORDER, policy.reject(f, f.time, f))
        assertNull(policy.reject(f, f.time.copy(wallTimeMillis = 1000)))
    }

    @Test fun reverseSectionAndBacktrackingKeepOriginalProfileDistance() {
        val vertices = listOf(vertex(0.0), vertex(1000.0))
        val definition = section(vertices).definition.copy(startMetres = 100.0, endMetres = 900.0,
            direction = TravelDirection.REVERSE)
        val tracker = SectionProgress(TrackSection(definition))
        val f = fix(800.0)
        val a = tracker.update(f, f.time).accepted!!
        assertEquals(800.0, a.originalDistanceMetres, 0.1)
        assertEquals(100.0, a.sectionTravelledMetres, 0.1)
        assertEquals(700.0, a.remainingMetres, 0.1)
        val back = fix(820.0, seconds = 20)
        assertTrue(tracker.update(back, back.time).accepted!!.sectionTravelledMetres < a.sectionTravelledMetres)
        assertEquals(ProjectionStatus.REJECTED_FIX, tracker.update(f, back.time).status)
    }

    @Test fun ordinaryVerticesDoNotBecomeBranchesWhenAccuracySpansSeveralSegments() {
        val sparse = listOf(vertex(0.0), vertex(100.0))
        val dense = (0..4).map { vertex(it * 25.0) }
        for (direction in TravelDirection.entries) {
            for (east in listOf(0.0, 12.5, 25.0, 50.0, 100.0)) {
                val input = fix(east, 7.0, accuracy = 30.0)
                val expected = SectionProgress(section(sparse, direction)).update(input, input.time)
                val actual = SectionProgress(section(dense, direction)).update(input, input.time)
                assertEquals(ProjectionStatus.MATCHED, expected.status)
                assertEquals(expected.status, actual.status, "east=$east direction=$direction")
                assertEquals(expected.accepted!!.originalDistanceMetres,
                    actual.accepted!!.originalDistanceMetres, 0.01)
                assertEquals(expected.accepted!!.remainingMetres, actual.accepted!!.remainingMetres, 0.01)
            }
        }
    }

    @Test fun localMinimaPreserveCornersClippedEndpointsAndActualBranches() {
        val corner = section(listOf(vertex(-50.0, 50.0), vertex(-25.0, 25.0), vertex(0.0),
            vertex(0.0), vertex(25.0, 25.0), vertex(50.0, 50.0)))
        val nearCorner = fix(0.0, -10.0, accuracy = 30.0)
        val result = SectionProgress(corner).update(nearCorner, nearCorner.time)
        assertEquals(ProjectionStatus.MATCHED, result.status)
        assertEquals(10.0, result.accepted!!.crossTrackMetres, 0.01)
        val line = section((0..4).map { vertex(it * 25.0) })
        val clipped = TrackSection(line.definition.copy(startMetres = 37.0, endMetres = 63.0))
        for ((east, chainage) in listOf(20.0 to 37.0, 80.0 to 63.0)) {
            val input = fix(east, accuracy = 30.0)
            val match = SectionProgress(clipped).update(input, input.time)
            assertEquals(ProjectionStatus.MATCHED, match.status)
            assertEquals(chainage, match.accepted!!.originalDistanceMetres, 0.01)
        }
        val loop = section((0..12).map { vertex(it * 25.0) } +
            (12 downTo 0).map { vertex(it * 25.0, 10.0) })
        val betweenBranches = fix(50.0, 5.0, accuracy = 30.0)
        val ambiguous = SectionProgress(loop).update(betweenBranches, betweenBranches.time)
        assertEquals(ProjectionStatus.AMBIGUOUS, ambiguous.status)
        assertEquals(2, ambiguous.candidates.size)
    }

    @Test fun delayedCallbacksCannotEraseTheCurrentBranchAnchor() {
        val tracker = SectionProgress(section(listOf(vertex(0.0), vertex(300.0),
            vertex(300.0, 10.0), vertex(0.0, 10.0))))
        val initial = fix(10.0, -5.0, seconds = 100)
        assertEquals(ProjectionStatus.MATCHED, tracker.update(initial, initial.time).status)
        val now = fix(10.0, seconds = 101).time
        val old = fix(10.0, seconds = 60)
        assertEquals(FixRejection.OUT_OF_ORDER, tracker.update(old, now).rejection)
        assertEquals(FixRejection.OUT_OF_ORDER,
            FixPolicy().reject(old.copy(horizontalAccuracyMetres = null), now, initial))
        assertEquals(FixRejection.OTHER_BOOT,
            FixPolicy().reject(old.copy(time = old.time.copy(bootId = "other")), now, initial))
        val next = fix(12.0, 9.0, seconds = 102)
        val matched = tracker.update(next, next.time)
        assertEquals(ProjectionStatus.MATCHED, matched.status)
        assertTrue(matched.accepted!!.originalDistanceMetres < 30)
    }

    @Test fun loopIsAmbiguousAtStartAndCannotJumpToEndFromAnchor() {
        val tracker = SectionProgress(section(listOf(vertex(0.0), vertex(300.0), vertex(300.0, 10.0), vertex(0.0, 10.0))))
        val ambiguous = fix(10.0, 5.0, accuracy = 8.0)
        assertEquals(ProjectionStatus.AMBIGUOUS, tracker.update(ambiguous, ambiguous.time).status)
        val start = fix(10.0, -5.0, seconds = 20)
        val first = tracker.update(start, start.time).accepted!!
        val nearOtherBranch = fix(20.0, 9.0, seconds = 25)
        val matched = tracker.update(nearOtherBranch, nearOtherBranch.time)
        assertEquals(ProjectionStatus.MATCHED, matched.status)
        assertTrue(matched.accepted!!.originalDistanceMetres < 30)
        assertTrue(first.originalDistanceMetres < 20)
    }

    @Test fun crossingExposesAmbiguityAndLargeMovementIsDiscontinuity() {
        val track = section(listOf(vertex(-100.0, -100.0), vertex(100.0, 100.0),
            vertex(-100.0, 100.0), vertex(100.0, -100.0)))
        val f = fix(0.0)
        assertEquals(ProjectionStatus.AMBIGUOUS, SectionProgress(track).update(f, f.time).status)
        val tracker = SectionProgress(section(listOf(vertex(0.0), vertex(1000.0))))
        tracker.update(f, f.time)
        val jump = fix(900.0, seconds = 11)
        assertEquals(ProjectionStatus.DISCONTINUITY, tracker.update(jump, jump.time).status)
        val atTheLimit = fix(900.0, seconds = 130)
        assertEquals(ProjectionStatus.DISCONTINUITY, tracker.update(atTheLimit, atTheLimit.time).status)
    }

    /** Follows [track] to [leaveAt], keeps off it for [seconds] and returns the tracker with the time it is then. */
    private fun detour(track: TrackSection, leaveAt: Pair<Double, Double>, away: Pair<Double, Double>, seconds: Long): Pair<SectionProgress, Long> {
        val tracker = SectionProgress(track)
        val start = fix(leaveAt.first, leaveAt.second)
        assertEquals(ProjectionStatus.MATCHED, tracker.update(start, start.time).status)
        for (s in 15..10 + seconds step 5) {
            val f = fix(away.first, away.second, seconds = s)
            assertEquals(ProjectionStatus.OFF_ROUTE, tracker.update(f, f.time).status)
        }
        return tracker to 10 + seconds
    }
    private fun SectionProgress.at(east: Double, north: Double, seconds: Long, accuracy: Double = 3.0) =
        fix(east, north, seconds, accuracy).let { update(it, it.time) }

    @Test fun aLongDetourIsMatchedAgainAsSoonAsTheLineIsInReach() {
        val line = section(listOf(vertex(0.0), vertex(3000.0)))
        for (seconds in listOf(60L, 115L, 125L, 180L, 3600L)) {
            val (tracker, now) = detour(line, 500.0 to 0.0, 550.0 to 60.0, seconds)
            val back = tracker.at(600.0, 20.0, now + 5)
            assertEquals(ProjectionStatus.MATCHED, back.status, "after $seconds s")
            assertEquals(2400.0, back.accepted!!.remainingMetres, 0.5)
        }
        // Farther on than he can have walked, so by some other way.
        val (tracker, now) = detour(line, 100.0 to 0.0, 500.0 to 60.0, 180)
        assertEquals(400.0, tracker.at(2600.0, 0.0, now + 5).accepted!!.remainingMetres, 0.5)
    }

    @Test fun comingBackAcrossTheReturnLegIsNotTakenForIt() {
        // Out 2 km and back 20 m beside it. The walker left the way out and comes back over the return leg.
        val track = section(listOf(vertex(0.0), vertex(2000.0), vertex(2000.0, 20.0), vertex(0.0, 20.0)))
        val (tracker, start) = detour(track, 300.0 to 0.0, 330.0 to 90.0, 180)
        var now = start
        for (north in 51 downTo 0 step 3) {
            now += 5
            val result = tracker.at(350.0, north.toDouble(), now)
            if (result.status == ProjectionStatus.MATCHED) assertEquals(350.0, result.accepted!!.originalDistanceMetres, 0.5, "$north m away")
            else assertTrue(north > 6, "still ${result.status} at $north m")
        }
        // Near the turn he can have walked to either leg, so neither is taken until they are far enough apart.
        val (near, later) = detour(track, 1900.0 to 0.0, 1900.0 to 90.0, 180)
        for (north in listOf(34.0, 20.0, 0.0)) assertEquals(ProjectionStatus.DISCONTINUITY, near.at(1900.0, north, later + 5 + (34 - north.toLong())).status)
    }

    @Test fun aShortCutToTheReturnLegIsNotTakenForTheWayOut() {
        // The return leg is 3.4 km along from the last match, too far to have been walked, but the walker stands on it.
        val track = section(listOf(vertex(0.0), vertex(2000.0), vertex(2000.0, 20.0), vertex(0.0, 20.0)))
        val (tracker, start) = detour(track, 300.0 to 0.0, 330.0 to 90.0, 180)
        for ((i, east) in (350 downTo 100 step 5).withIndex())
            assertEquals(ProjectionStatus.DISCONTINUITY, tracker.at(east.toDouble(), 20.0, start + 5 * (i + 1)).status, "$east m from the start")
        // Match here starts afresh.
        tracker.resetContinuity()
        assertEquals(95.0, tracker.at(95.0, 20.0, start + 300).accepted!!.remainingMetres, 0.5)
    }

    @Test fun aLineOverItselfStaysAmbiguousUntilItLeavesItself() {
        // A spur walked to its end and back on the way along.
        val track = section(listOf(vertex(0.0), vertex(500.0), vertex(500.0, 300.0), vertex(500.0), vertex(1500.0)))
        val (tracker, now) = detour(track, 500.0 to 295.0, 580.0 to 295.0, 180)
        assertEquals(ProjectionStatus.AMBIGUOUS, tracker.at(500.0, 150.0, now + 30).status)
        val on = tracker.at(600.0, 0.0, now + 200)
        assertEquals(ProjectionStatus.MATCHED, on.status)
        assertEquals(900.0, on.accepted!!.remainingMetres, 0.5)
        // Twice round: no lap is ever guessed.
        val lap = listOf(vertex(0.0), vertex(400.0), vertex(400.0, 400.0), vertex(0.0, 400.0))
        val laps = SectionProgress(section(lap + lap + vertex(0.0)))
        for (s in 10L..400L step 10) assertEquals(ProjectionStatus.AMBIGUOUS, laps.at(200.0, 0.0, s).status)
    }

    @Test fun oneStrayPositionDuringADetourOnlyDelaysTheMatch() {
        val line = section(listOf(vertex(0.0), vertex(4000.0)))
        val (tracker, now) = detour(line, 1000.0 to 0.0, 1050.0 to 60.0, 180)
        assertEquals(ProjectionStatus.MATCHED, tracker.at(1700.0, 0.0, now + 5).status)
        assertEquals(ProjectionStatus.OFF_ROUTE, tracker.at(1050.0, 60.0, now + 10).status)
        assertEquals(ProjectionStatus.DISCONTINUITY, tracker.at(1060.0, 0.0, now + 15).status)
        assertEquals(1070.0, tracker.at(1070.0, 0.0, now + 126).accepted!!.originalDistanceMetres, 0.5)
    }

    @Test fun aMatchFromBeforeARestartOfThePhoneIsNoAnchor() {
        val tracker = SectionProgress(section(listOf(vertex(0.0), vertex(3000.0))))
        tracker.at(100.0, 0.0, 500)
        val after = fix(2000.0, seconds = 5).let { it.copy(time = it.time.copy(bootId = "next")) }
        assertEquals(2000.0, tracker.update(after, after.time).accepted!!.originalDistanceMetres, 0.5)
    }

    @Test fun repeatsZeroLengthAndImmutableGeometry() {
        val input = mutableListOf(vertex(0.0), vertex(0.0), vertex(100.0))
        val section = section(input)
        input.clear()
        val f = fix(20.0)
        val result = SectionProgress(section).update(f, f.time)
        assertEquals(20.0, result.accepted!!.originalDistanceMetres, 0.1)
        val zero = SectionProgress(section(listOf(vertex(0.0), vertex(0.0))))
        assertEquals(0.0, zero.update(f, f.time).accepted!!.remainingMetres)
        assertEquals(0.0, SectionProgress(section(listOf(vertex(0.0)))).update(f, f.time).accepted!!.remainingMetres)
    }

    @Test fun missingOrDifferentDatumElevationNeverInterpolated() {
        val height = Height(30.0, HeightDatum.NZVD2016)
        val f = fix(50.0)
        fun elevation(end: Height?) = SectionProgress(section(listOf(vertex(0.0, height = height),
            vertex(100.0, height = end)))).update(f, f.time).accepted!!.profileElevation
        assertNull(elevation(null))
        assertNull(elevation(Height(60.0, HeightDatum.WGS84_ELLIPSOID)))
        assertEquals(45.0, elevation(Height(60.0, HeightDatum.NZVD2016))!!.metres, 0.01)
    }

    @Test fun independentPartsMustBeExplicitAndStaleDiagnosticsRemainStale() {
        val first = section(listOf(vertex(0.0), vertex(100.0)))
        val beyond = first.definition.copy(endMetres = 150.0)
        assertFailsWith<IllegalArgumentException> { TrackSection(beyond) }
        val snapshot = GnssSnapshot(fix(0.0).time, listOf(SatelliteSnapshot(1, "GPS", true, null, null, null, null)))
        assertEquals(1, snapshot.usedCount)
        assertFalse(snapshot.isFresh(snapshot.time.copy(bootId = "reboot")))
        assertFalse(snapshot.isFresh(snapshot.time.copy(elapsedNanos = 30_000_000_000)))
        assertNull(SensorValues.azimuth(400.0))
        assertNull(SensorValues.nonNegative(Double.NaN))
        assertNull(SensorValues.headingError(-1.0))
    }
}
