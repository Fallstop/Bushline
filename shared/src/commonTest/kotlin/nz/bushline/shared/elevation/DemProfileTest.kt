package nz.bushline.shared.elevation

import nz.bushline.shared.elevationpolicy.PolicyDate
import nz.bushline.shared.elevationpolicy.SourceKind
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.tileapi.CellIndex
import nz.bushline.shared.tileapi.Layer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.*

class DemProfileTest {
    private val hash = "b".repeat(64)
    private val size = 8
    private val today = PolicyDate(2026, 11, 3)
    private val start = LatLon(-43.5, 170.0)
    private fun mx(lon: Double) = (lon + 180) / 360
    private fun my(lat: Double) = (1 - ln(tan(PI / 4 + lat * PI / 360)) / PI) / 2
    private val cx = floor(mx(start.lon) * 1024).toInt()
    private val cy = floor(my(start.lat) * 1024).toInt()

    private fun source(id: String, datum: String) =
        """{"id":"$id","title":"$id","licence":"CC-BY-4.0","licenceUrl":"https://creativecommons.org/licenses/by/4.0/","licensors":[],"producers":[],"verticalDatum":"$datum"}"""
    private val layerJson = """{"tilejson":"3.0.0","name":"Elevation","tiles":["/v1/r/r1/t/elevation/{z}/{x}/{y}"],"minzoom":10,"maxzoom":11,
        "bounds":[166,-48,179,-34],"attribution":"Test","bushline":{"kind":"raster","format":"webp","tileCompression":"none","tileSize":$size,"cellZoom":10,
        "dem":{"encoding":"mapbox","baseShift":-10000.0,"interval":0.1,"nodata":"alpha0","unit":"metre"},
        "cells":{"url":"/v1/r/r1/layers/elevation/cells.json","sha256":"$hash","bytes":200,"count":2},
        "sources":[${source("lidar", "NZVD2016")},${source("base", "unverified")}]}}"""
    private val layer = Layer.parse(layerJson.encodeToByteArray(), "r1", "elevation")
    private fun cell(x: Int, src: String, max: Int = 11) = """{"x":$x,"y":$cy,"sha256":"$hash","bytes":1,"minzoom":10,"maxzoom":$max,"sourceIds":[$src]}"""
    private fun index(baseMax: Int = 11) = CellIndex.parse(("""{"schemaVersion":1,"layer":"elevation","release":"r1","cellZoom":10,"cells":[""" +
        cell(cx, "\"lidar\"") + "," + cell(cx + 1, "\"lidar\",\"base\"", baseMax) + "]}").encodeToByteArray(), layer)
    private val index = index()

    /** Heights linear in Mercator, so bilinear interpolation of pixel centres is exact. */
    private fun plane(mx: Double, my: Double) = 1000 + 40_000 * (mx - 0.97) + 25_000 * (my - 0.69)

    private class Tiles(val build: (Int, Int, Int) -> DemFetch) : DemTiles {
        val calls = mutableListOf<Triple<Int, Int, Int>>()
        override fun fetch(z: Int, x: Int, y: Int): DemFetch { calls += Triple(z, x, y); return build(z, x, y) }
    }

    private fun tile(z: Int, x: Int, y: Int, hole: (Int, Int) -> Boolean = { _, _ -> false }): DemFetch {
        val world = (size shl z).toDouble()
        val enc = DemEncoding(-10000.0, 0.1)
        val argb = IntArray(size * size) { i ->
            val c = x * size + i % size; val r = y * size + i / size
            if (hole(c, r)) return@IntArray 0
            val v = ((plane((c + 0.5) / world, (r + 0.5) / world) + 10000) / 0.1).roundToInt()
            (0xFF shl 24) or v
        }
        return DemFetch.Found(DemTile.decode(argb, size, enc))
    }

    private fun alignment() = DemAlignment(SourceKind.MAP_SELECTION, "r1", hash)
    private fun build(parts: List<List<LatLon>>, tiles: DemTiles, date: PolicyDate = today) =
        DemProfiles.build(parts, DemSampler(index, tiles), alignment(), date)
    private fun ready(r: DemProfileResult) = (r as DemProfileResult.Ready).profile

    /** A metre between samples. NaN is no height. */
    private fun profile(heights: FloatArray, partsAt: List<Int> = emptyList()) = DemProfile(DoubleArray(heights.size) { it.toDouble() },
        DoubleArray(heights.size) { start.lat }, DoubleArray(heights.size) { start.lon + it * 1e-5 }, heights,
        ByteArray(heights.size) { i ->
            if (i in partsAt) DemProfile.PART.toByte()
            else if (i > 0 && !heights[i].isNaN() && !heights[i - 1].isNaN()) DemProfile.SUPPORTED.toByte() else 0
        }, 1.0, 13, alignment())

    @Test fun readsMapboxEncodingAndRefusesOthers() {
        val enc = DemEncoding.of(layer)!!
        assertTrue(enc.drawableByMapLibre)
        assertEquals(1234.5, enc.height((1 shl 16) or (182 shl 8) or 217), 1e-9)
        assertNull(DemEncoding.of(Layer.parse(layerJson.replace("\"mapbox\"", "\"terrarium\"").encodeToByteArray(), "r1", "elevation")))
        assertNull(DemEncoding.of(Layer.parse(layerJson.replace("\"alpha0\"", "\"zero\"").encodeToByteArray(), "r1", "elevation")))
    }

    @Test fun alphaZeroAndPartialAlphaAreNoData() {
        val t = DemTile.decode(intArrayOf(0x00000000, 0xFF000000.toInt() or 100000, 0x80000000.toInt() or 100000, 0xFF000000.toInt()), 2, DemEncoding(-10000.0, 0.1))
        assertTrue(t.at(0, 0).isNaN()); assertEquals(0f, t.at(1, 0)); assertTrue(t.at(0, 1).isNaN()); assertEquals(-10000f, t.at(1, 1))
    }

    @Test fun bilinearIsExactOnAPlaneAcrossTileEdges() {
        val s = DemSampler(index, Tiles { z, x, y -> tile(z, x, y) })
        for (k in 0 until 40) {
            val lat = start.lat + 0.001 * k; val lon = start.lon + 0.0031 * k
            val p = s.sample(lat, lon) as DemPoint.Height
            assertEquals(plane(mx(lon), my(lat)), p.metres, 0.06)
            assertEquals(11, p.zoom)
        }
    }

    @Test fun holeIsAGapNeverFilled() {
        val holeCol = floor(mx(start.lon) * size * 2048).toInt() + 5
        val tiles = Tiles { z, x, y -> tile(z, x, y) { c, _ -> z == 11 && c == holeCol } }
        val end = LatLon(start.lat, start.lon + 0.25)
        val p = ready(build(listOf(listOf(start, end)), tiles))
        assertFalse(p.complete)
        val gap = p.gaps.single()
        assertEquals(DemGap.NO_DATA, gap.why)
        assertNull(p.elevationAt((gap.from + gap.to) / 2))
        assertTrue(p.coveredMetres < p.length)
        assertTrue(gap.to - gap.from < 4 * p.spacingMetres, "gap spans only the hole's support: ${gap.to - gap.from}")
        assertTrue(p.runs(50).size == 2)
    }

    @Test fun datumFollowsTheCellSources() {
        val tiles = Tiles { z, x, y -> tile(z, x, y) }
        val inLidar = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.05))), tiles))
        assertEquals(DatumSummary.NZVD2016, inLidar.datum)
        val across = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.4))), tiles))
        assertEquals(DatumSummary.MIXED, across.datum)
        assertTrue(across.verifiedMetres in 1.0..across.coveredMetres - 1)
    }

    @Test fun unavailableFallsBackToCoarserZoomButEmptyDoesNot() {
        val offline = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.05))),
            Tiles { z, x, y -> if (z == 11) DemFetch.Unavailable else tile(z, x, y) }))
        assertEquals(10, offline.coarsestZoom); assertTrue(offline.complete)
        val sea = Tiles { z, x, y -> if (z == 11) DemFetch.Empty else tile(z, x, y) }
        val p = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.05))), sea))
        assertFalse(p.hasHeights); assertEquals(DemGap.NO_DATA, p.gaps.single().why)
        assertTrue(sea.calls.none { it.first == 10 })
        val none = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.05))), Tiles { _, _, _ -> DemFetch.Unavailable }))
        assertEquals(DemGap.NOT_ON_PHONE, none.gaps.single().why)
    }

    @Test fun partsAreNeverJoined() {
        val a = listOf(start, LatLon(start.lat, start.lon + 0.03))
        val b = listOf(LatLon(start.lat + 0.02, start.lon + 0.05), LatLon(start.lat + 0.02, start.lon + 0.08))
        val p = ready(build(listOf(a, b), Tiles { z, x, y -> tile(z, x, y) }))
        assertEquals(1, p.partStarts.size)
        assertTrue(p.complete)
        val join = p.partStarts.single()
        val i = (0 until p.size).first { p.partStart(it) }
        assertFalse(p.supportedFromPrevious(i))
        assertEquals(p.distanceAt(i - 1), join, 1e-6)
        assertEquals(b.first().lat, p.positionAt(join)!!.lat, 1e-9)
        assertEquals(2, p.runs(100).size)
    }

    @Test fun climbUsesHysteresisAndPolicyHorizonRefuses() {
        val tiles = Tiles { z, x, y -> tile(z, x, y) }
        val line = listOf(start, LatLon(start.lat, start.lon + 0.2), start)
        val p = ready(build(listOf(line), tiles))
        val rise = plane(mx(start.lon + 0.2), my(start.lat)) - plane(mx(start.lon), my(start.lat))
        // Even sampling can fall up to half a spacing short of the turn.
        val slack = rise * p.spacingMetres / (p.length / 2) + 0.2
        assertEquals(rise, p.ascentMetres, nz.bushline.shared.route.ElevationProfile.HYSTERESIS_M + slack)
        assertEquals(p.ascentMetres, p.descentMetres, 0.2)
        assertTrue(abs(p.maxMetres!! - p.minMetres!! - rise) < slack)
        assertIs<DemProfileResult.Refused>(build(listOf(line), tiles, PolicyDate(2040, 1, 1)))
        assertIs<DemProfileResult.Refused>(DemProfiles.build(listOf(line), DemSampler(index, tiles),
            DemAlignment(SourceKind.UNKNOWN, "r1", hash), today))
    }

    @Test fun longLinesStillCheckEveryPixel() {
        val holeCol = floor(mx(start.lon) * size * 2048).toInt() + 3
        val s = DemSampler(index, Tiles { z, x, y -> tile(z, x, y) { c, _ -> z == 11 && c == holeCol } })
        val line = listOf(start, LatLon(start.lat, start.lon + 0.25))
        val sparse = ready(DemProfiles.build(listOf(line), s, alignment(), today, maxSamples = 4))
        assertTrue(sparse.size <= 6 && sparse.spacingMetres > 3 * s.pixelMetres(start.lat))
        assertEquals(DemGap.NO_DATA, sparse.gaps.single().why, "both ends have heights, the hole is between them")
        assertTrue(s.pixelMetres(start.lat) > 1000)
    }

    @Test fun joinWithACoarserNeighbourFallsBackInsteadOfGapping() {
        val coarse = index(baseMax = 10)
        // As the server does: the coarser cell has no z11 tiles.
        val tiles = Tiles { z, x, y -> if (z == 11 && x shr 1 == cx + 1) DemFetch.Empty else tile(z, x, y) }
        val edge = (cx + 1) / 1024.0 * 360 - 180
        val p = ready(DemProfiles.build(listOf(listOf(LatLon(start.lat, edge - 0.05), LatLon(start.lat, edge + 0.05))),
            DemSampler(coarse, tiles), alignment(), today))
        assertTrue(p.complete, "gaps: ${p.gaps}")
        assertEquals(10, p.coarsestZoom)
        assertFalse(p.degraded)
    }

    @Test fun datumNeedsEveryCornerCellAndUnavailableFallbackIsDegraded() {
        val edge = (cx + 1) / 1024.0 * 360 - 180
        val s = DemSampler(index, Tiles { z, x, y -> tile(z, x, y) })
        // Just inside the LiDAR cell, but bilinear also reads a pixel from the cell with the 8 m base.
        val world = size * 2048.0
        val lon = ((mx(edge) * world - 0.25) / world) * 360 - 180
        assertEquals(HeightDatumStatus.UNVERIFIED, (s.sample(start.lat, lon) as DemPoint.Height).datum)
        val offline = DemSampler(index, Tiles { z, x, y -> if (z == 11) DemFetch.Unavailable else tile(z, x, y) })
        offline.sample(start.lat, start.lon)
        assertTrue(offline.degraded)
    }

    @Test fun drawnRunsKeepTheirEndsAndJoinsReadTheNextPart() {
        val holeCol = floor(mx(start.lon) * size * 2048).toInt() + 5
        val p = ready(build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.25))),
            Tiles { z, x, y -> tile(z, x, y) { c, _ -> z == 11 && c == holeCol } }))
        val gap = p.gaps.single()
        val runs = p.runs(3)
        assertEquals(0.0, runs.first().first().first)
        assertTrue(abs(runs.first().last().first - gap.from) < 1e-6, "first run ends at the gap")
        assertTrue(abs(runs.last().first().first - gap.to) < 1e-6, "second run starts at the gap")
        assertEquals(p.length, runs.last().last().first, 1e-6)
        val a = listOf(start, LatLon(start.lat, start.lon + 0.03))
        val b = listOf(LatLon(start.lat + 0.02, start.lon + 0.05), LatLon(start.lat + 0.02, start.lon + 0.08))
        val two = ready(build(listOf(a, b), Tiles { z, x, y -> tile(z, x, y) }))
        val join = two.partStarts.single()
        assertEquals(plane(mx(b.first().lon), my(b.first().lat)), two.elevationAt(join)!!, 0.06)
    }

    @Test fun aHoleFoundAfterAnUnreadableFinerTileIsNotCalledNoData() {
        val holeCol = floor(mx(start.lon) * size * 1024).toInt()
        val s = DemSampler(index, Tiles { z, x, y -> if (z == 11) DemFetch.Unavailable else tile(z, x, y) { c, _ -> z == 10 && c == holeCol } })
        val inHole = (holeCol + 0.5) / (size * 1024.0) * 360 - 180
        assertEquals(DemPoint.Missing(DemGap.NOT_ON_PHONE), s.sample(start.lat, inHole))
        assertFalse(s.degraded, "no coarser height stood in")
    }

    @Test fun anUnreadableStretchInsideASparseIntervalIsLabelledAsSuch() {
        val col = floor(mx(start.lon) * size * 2048).toInt() + 4
        // Unreadable at every zoom, but only in one tile column that no sparse sample lands on.
        val tiles = Tiles { z, x, y -> if (x == col / size shr (11 - z)) DemFetch.Unavailable else tile(z, x, y) }
        val p = ready(DemProfiles.build(listOf(listOf(start, LatLon(start.lat, start.lon + 0.25))), DemSampler(index, tiles), alignment(), today, maxSamples = 4))
        assertTrue(p.gaps.isNotEmpty())
        assertTrue(p.gaps.all { it.why == DemGap.NOT_ON_PHONE }, "${p.gaps}")
    }

    @Test fun climbAheadStartsFromTheHeightWhereYouAre() {
        val end = LatLon(start.lat, start.lon + 0.2)
        val p = ready(build(listOf(listOf(start, end)), Tiles { z, x, y -> tile(z, x, y) }))
        val from = p.length * 0.37
        val (up, down) = p.climb(from)
        val rise = p.elevationAt(p.length)!! - p.elevationAt(from)!!
        assertTrue(rise - up in 0.0..nz.bushline.shared.route.ElevationProfile.HYSTERESIS_M, "rise $rise climb $up")
        assertEquals(0.0, down)
    }

    @Test fun climbLeftIsTheWholeAtTheStartNothingAtTheEndAndOnlyFallsBetween() {
        // In a dip too small to count, the way out of it is no climb either.
        assertEquals(0.0 to 0.0, profile(floatArrayOf(4f, 1f, 5.5f)).climb(1.0))
        val rise = profile(FloatArray(5) { 2.5f * it })
        assertEquals(listOf(10.0, 7.5, 5.0, 2.5, 0.0), (0..4).map { rise.climb(it.toDouble()).first })
        val rng = Random(20)
        repeat(300) { round ->
            var h = 500.0
            val slope = rng.nextDouble(0.5, 12.0)
            val heights = FloatArray(rng.nextInt(2, 120)) { h += rng.nextDouble(-slope, slope); if (rng.nextInt(25) == 0) Float.NaN else h.toFloat() }
            val p = profile(heights, partsAt = List(rng.nextInt(3)) { rng.nextInt(1, heights.size) })
            assertEquals(p.ascentMetres to p.descentMetres, p.climb(0.0))
            assertEquals(0.0 to 0.0, p.climb(p.length))
            var (up, down) = p.climb(0.0)
            for (at in (List(200) { rng.nextDouble(p.length) } + List(p.size, p::distanceAt)).sorted()) {
                val left = p.climb(at)
                assertTrue(left.first in 0.0..up && left.second in 0.0..down, "round $round at $at: $left after ${up to down}")
                up = left.first; down = left.second
            }
        }
    }

    @Test fun policyAreaAndPartCapRefuse() {
        val chathams = listOf(LatLon(-43.95, -176.55), LatLon(-43.9, -176.5))
        assertIs<DemProfileResult.Refused>(build(listOf(chathams), Tiles { z, x, y -> tile(z, x, y) }))
        val many = List(DemProfiles.MAX_SAMPLES / 4 + 1) { listOf(start, LatLon(start.lat, start.lon + 0.0001)) }
        assertIs<DemProfileResult.Refused>(build(many, Tiles { z, x, y -> tile(z, x, y) }))
    }

    @Test fun loneHeightsAreNotReportedAndNeighbourCellsAreRecorded() {
        // Samples 0-1 covered, 3 (99 m) alone between gaps, 5-6 covered.
        val nan = Float.NaN
        val f = DemProfile.SUPPORTED.toByte()
        val p = DemProfile(DoubleArray(7) { it.toDouble() }, DoubleArray(7) { start.lat }, DoubleArray(7) { start.lon + it * 1e-5 },
            floatArrayOf(10f, 11f, nan, 99f, nan, 12f, 13f), byteArrayOf(0, f, 0, 0, 0, 0, f), 1.0, 13, alignment())
        assertNull(p.elevationAt(3.0), "lone height")
        assertEquals(11.0, p.elevationAt(1.0)!!, 1e-6)
        assertEquals(13.0, p.maxMetres!!, 1e-6)
        assertEquals(10.0, p.minMetres!!, 1e-6)
        // A line just inside the LiDAR cell still records the base cell its bilinear pixels read.
        val edge = (cx + 1) / 1024.0 * 360 - 180
        val world = size * 2048.0
        val inside = ((mx(edge) * world - 0.25) / world) * 360 - 180
        val q = ready(build(listOf(listOf(LatLon(start.lat, inside), LatLon(start.lat + 0.01, inside))), Tiles { z, x, y -> tile(z, x, y) }))
        assertTrue(((cx + 1).toLong() shl 32 or cy.toLong()) in q.cells)
        assertEquals(DatumSummary.UNVERIFIED, q.datum)
    }

    @Test fun anUnverifiedStretchInsideASparseIntervalIsNotCountedVerified() {
        // One interval out and back: both ends in the LiDAR cell, only the checks between them reach the base cell.
        val west = cx / 1024.0 * 360 - 180
        val line = listOf(LatLon(start.lat, west + 0.02), LatLon(start.lat, west + 0.45), LatLon(start.lat, west + 0.03))
        val p = ready(DemProfiles.build(listOf(line), DemSampler(index, Tiles { z, x, y -> tile(z, x, y) }), alignment(), today, maxSamples = 3))
        assertEquals(2, p.size)
        assertTrue(p.complete)
        assertEquals(0.0, p.verifiedMetres)
        assertEquals(DatumSummary.UNVERIFIED, p.datum)
    }
}
