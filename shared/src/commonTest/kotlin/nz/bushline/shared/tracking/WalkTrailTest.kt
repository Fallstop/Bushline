package nz.bushline.shared.tracking

import kotlin.test.*
import nz.bushline.shared.geo.Polyline

class WalkTrailTest {
    private var seq = 0L
    private fun at(s: Long) = ClockReading("b", s * 1_000_000_000, 1_790_000_000_000 + s * 1000)
    private fun record(kind: RecordKind, s: Long, lon: Double? = null, gap: GapReason? = null) = SessionRecord(seq++, kind, at(s), "w",
        fix = lon?.let { PositionFix(-41.0, it, at(s), "gps", false, 5.0) }, gap = gap)

    @Test fun gapsPausesAndResumesEndRunsAndNothingIsMeasuredAcrossThem() {
        val records = listOf(
            record(RecordKind.START, 0),
            record(RecordKind.FIX, 1, 173.000), record(RecordKind.FIX, 2, 173.001),
            record(RecordKind.GAP, 3, gap = GapReason.LOST_FIX),
            record(RecordKind.FIX, 40, 173.010), record(RecordKind.FIX, 41, 173.011),
            record(RecordKind.PAUSE, 42, gap = GapReason.PAUSED), record(RecordKind.RESUME, 60),
            record(RecordKind.FIX, 61, 173.020),
            // A reader that never saw recovery's pause still splits at the resume.
            record(RecordKind.RESUME, 70), record(RecordKind.FIX, 71, 173.030), record(RecordKind.FIX, 72, 173.031),
            record(RecordKind.STOP, 73),
        )
        val trail = WalkTrail.of(records)
        val runs = trail.runs()
        assertEquals(listOf(2, 2, 1, 2), runs.map { it.size })
        val joined = Polyline.partsLength(runs.map { r -> r.map { it.at } })
        assertEquals(joined, trail.metres, 1e-6)
        // Three 0.001° steps of longitude at 41° S, about 84 m each; the jumps between runs are not counted.
        assertEquals(3 * 84.0, trail.metres, 1.5)
    }

    @Test fun anEmptyOrFixlessJournalHasNoRunsAndNoDistance() {
        val trail = WalkTrail.of(listOf(record(RecordKind.START, 0), record(RecordKind.GAP, 1, gap = GapReason.REJECTED_FIX), record(RecordKind.STOP, 2)))
        assertTrue(trail.runs().isEmpty())
        assertEquals(0.0, trail.metres)
    }

    @Test fun runsIsASnapshotThatLaterFixesDoNotChange() {
        val trail = WalkTrail()
        trail.take(record(RecordKind.FIX, 1, 173.0))
        val before = trail.runs()
        trail.take(record(RecordKind.FIX, 2, 173.001))
        assertEquals(1, before.single().size)
        assertEquals(2, trail.runs().single().size)
    }

    @Test fun prefixViewsSurviveGapsAndRepeatedArrayGrowth() {
        val trail = WalkTrail()
        val views = mutableListOf<List<List<nz.bushline.shared.geo.LatLon>>>()
        repeat(200) { n ->
            repeat(7) { k ->
                trail.take(record(RecordKind.FIX, 1L + n * 7 + k, 173 + n / 1000.0 + k / 100_000.0))
                if (k == 1) views += trail.positions()
            }
            trail.take(record(RecordKind.PAUSE, 8L + n * 7))
        }
        for ((n, view) in views.withIndex()) {
            assertEquals(n + 1, view.size)
            assertEquals(2, view.last().size)
            assertEquals(173 + n / 1000.0, view.last().first().lon)
            if (n > 0) assertEquals(7, view[n - 1].size)
            assertFailsWith<IndexOutOfBoundsException> { view[n + 1] }
            assertFailsWith<IndexOutOfBoundsException> { view[n][2] }
            assertFailsWith<IndexOutOfBoundsException> { view[n][-1] }
        }
        assertEquals(trail.runs().map { run -> run.map { it.at } }, trail.positions())
    }
}
