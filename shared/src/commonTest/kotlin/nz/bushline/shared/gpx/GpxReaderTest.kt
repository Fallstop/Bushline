package nz.bushline.shared.gpx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GpxReaderTest {
    private fun read(s: String, limits: GpxLimits = GpxLimits()) = GpxReader.read(s.encodeToByteArray(), limits)
    private fun ok(s: String) = assertIs<GpxResult.Read>(read(s)).file
    private inline fun <reified P : GpxProblem> fails(s: String, limits: GpxLimits = GpxLimits()): P =
        assertIs<P>(assertIs<GpxResult.Failed>(read(s, limits)).problem)

    @Test fun garminTrackKeepsSegmentsHeightsAndTimesAndIgnoresExtensions() {
        val f = ok(GpxSamples.GARMIN)
        assertEquals("1.1", f.version)
        assertEquals("eTrex 32x", f.creator)
        val t = f.lines.single()
        assertEquals(GpxLine.Kind.TRACK, t.kind)
        assertEquals("Routeburn day 1", t.name)
        assertEquals(listOf(3, 3), t.segments.map { it.size })
        val first = t.segments[0][0]
        assertEquals(-44.7192610, first.lat)
        assertEquals(168.2759430, first.lon)
        assertEquals(457.21, first.ele)
        assertEquals(GpxTime.parse("2026-02-14T19:02:11Z"), first.t)
        val w = f.waypoints.single()
        assertEquals("Routeburn Falls Hut", w.name)
        assertEquals("Hut", w.desc)
        assertEquals("Lodging", w.sym)
        assertEquals(1001.5, w.at.ele)
        assertTrue(!f.leftOut.any)
    }

    @Test fun stravaTrackIsTimedWithSevenDecimalCoordinates() {
        val t = ok(GpxSamples.STRAVA).lines.single()
        assertEquals("Tongariro Alpine Crossing", t.name)
        assertEquals("hiking", t.type)
        assertEquals(5, t.pointCount)
        assertEquals(-39.1258341, t.segments[0][0].lat)
        assertEquals(1767465912000L, t.segments[0][0].t)
        assertEquals(1868.6, t.segments[0].maxOf { it.ele!! })
    }

    @Test fun gpx10RouteReadsNameFromTheRootAndPointsWithoutHeights() {
        val f = ok(GpxSamples.ROUTE_ONLY)
        assertEquals("1.0", f.version)
        assertEquals("Abel Tasman: Marahau to Anchorage", f.name)
        val r = f.lines.single()
        assertEquals(GpxLine.Kind.ROUTE, r.kind)
        assertEquals("Coast Track, northbound", r.desc)
        assertEquals(4, r.segments.single().size)
        assertTrue(r.segments.single().all { it.ele == null && it.t == null })
    }

    @Test fun waypointsDecodeCdataEntitiesAndMacronsAndKeepMissingNamesMissing() {
        val f = ok(GpxSamples.WAYPOINTS_ONLY)
        assertEquals("Kahurangi huts", f.name)
        assertEquals(3, f.waypoints.size)
        assertEquals("<p>28 bunks &amp; a gas cooker</p>", f.waypoints[0].desc)
        assertEquals("Gouland Downs Hut – \"historic\"", f.waypoints[1].name)
        assertEquals("Wētā & cave formations nearby", f.waypoints[1].desc)
        assertNull(f.waypoints[2].name)
        assertNull(f.waypoints[2].at.ele)
        assertTrue(f.lines.isEmpty())
    }

    @Test fun prefixedGpxElementsAreRead() {
        assertEquals("Prefixed", ok(GpxSamples.PREFIXED).lines.single().name)
    }

    @Test fun messyTracksDropOnlyWhatCannotBeDrawnAndCountIt() {
        val f = ok(GpxSamples.MESSY)
        assertEquals(2, f.lines.size)
        for (line in f.lines) assertEquals(listOf(2, 2), line.segments.map { it.size })
        assertNull(f.lines[1].name)
        assertEquals(LeftOut(badCoordinates = 1, zeroZero = 1, shortSegments = 3, emptyLines = 1), f.leftOut)
    }

    @Test fun brokenPointsSplitRoutesAndCannotMakeLinesOfIsolatedPositions() {
        val a = """<rtept lat="-41" lon="174"/>"""
        val b = """<rtept lat="-41" lon="174.001"/>"""
        val gap = """<rtept lat="north" lon="171"/>"""
        val route = """<gpx><rte>$a$b$gap$b$a</rte></gpx>"""
        val line = ok(route).lines.single()
        assertEquals(listOf(2, 2), line.segments.map { it.size })
        fails<GpxProblem.TooManySegments>(route, GpxLimits(maxSegments = 1))
        fails<GpxProblem.NoUsablePoints>("<gpx><rte>$a$gap$b</rte></gpx>")
        fails<GpxProblem.NoUsablePoints>("<gpx><trk><trkseg>$a$gap$b</trkseg></trk></gpx>".replace("rtept", "trkpt"))
    }

    @Test fun timedFixesBetweenGapsReopenAsPlacesWithoutJoiningThem() {
        val file = """<gpx creator="Bushline"><trk><name>Morning</name>
            <trkseg><trkpt lat="-41" lon="174"><time>1970-01-01T00:00:05Z</time></trkpt></trkseg>
            <trkseg><trkpt lat="-41" lon="175"><time>1970-01-01T00:01:00Z</time></trkpt></trkseg>
            </trk></gpx>"""
        val saved = ok(file)
        assertTrue(saved.lines.isEmpty() && !saved.leftOut.any)
        assertEquals(listOf(5000L, 60000L), saved.waypoints.map { it.at.t })
        assertEquals("Morning · Fix 2", saved.waypoints.last().name)
        fails<GpxProblem.TooManyWaypoints>(file, GpxLimits(maxWaypoints = 1))
    }

    @Test fun malformedAndTruncatedFilesSayWhereAndWhy() {
        val m = fails<GpxProblem.Malformed>(GpxSamples.MALFORMED)
        assertEquals(3, m.line)
        assertTrue("</trkseg>" in m.message && "</trkpt>" in m.message, m.message)
        assertTrue(fails<GpxProblem.Truncated>(GpxSamples.TRUNCATED).message.contains("finished downloading"))
    }

    @Test fun anyDtdIsRefusedBeforeAnEntityIsRead() {
        fails<GpxProblem.Dtd>(GpxSamples.BILLION_LAUGHS)
        fails<GpxProblem.Dtd>(GpxSamples.EXTERNAL_ENTITY)
    }

    @Test fun undeclaredEntitiesStayAsWrittenAndNumericOnesDecode() {
        val f = ok("""<gpx><wpt lat="-41" lon="173"><name>A&nbsp;B &#x1F3D4; &#0; &amp;</name></wpt></gpx>""")
        assertEquals("A&nbsp;B 🏔 &#0; &", f.waypoints.single().name)
    }

    @Test fun sizeAndCountLimitsFailHonestlyInsteadOfTruncating() {
        val big = GpxSamples.longTrack(2_000, pad = "<extensions><x>${"y".repeat(200)}</x></extensions>")
        val tooBig = fails<GpxProblem.TooLarge>(big, GpxLimits(maxBytes = 100_000))
        assertTrue(tooBig.bytes > 100_000)
        assertEquals(500, fails<GpxProblem.TooManyPoints>(GpxSamples.longTrack(501), GpxLimits(maxPoints = 500)).limit)
        val wpts = "<gpx>" + (1..11).joinToString("") { "<wpt lat=\"-41\" lon=\"173.$it\"/>" } + "</gpx>"
        fails<GpxProblem.TooManyWaypoints>(wpts, GpxLimits(maxWaypoints = 10))
        val deep = "<gpx>" + "<extensions>".repeat(80) + "</extensions>".repeat(80) + "</gpx>"
        fails<GpxProblem.Malformed>(deep)
    }

    @Test fun ampersandsWithoutSemicolonsCostLinearTime() {
        val amps = "&".repeat(2_000_000)
        val s = "<gpx x=\"$amps\"><wpt lat=\"-41\" lon=\"173\"><name>$amps</name></wpt></gpx>"
        val name = ok(s).waypoints.single().name!!
        assertEquals(4_000, name.length)
        assertTrue(name.endsWith("…"), "a cut field says so")
    }

    @Test fun aHugeRealisticTrackReadsWithinTheDefaultLimits() {
        val f = ok(GpxSamples.longTrack(100_000))
        assertEquals(100_000, f.lines.single().pointCount)
        fails<GpxProblem.TooManyPoints>(GpxSamples.longTrack(100_001))
    }

    @Test fun otherFormatsAreNamedSoTheMessageCanSayWhatToDo() {
        assertEquals(GpxProblem.Format.KML, fails<GpxProblem.NotGpx>(GpxSamples.KML).format)
        assertEquals(GpxProblem.Format.HTML, fails<GpxProblem.NotGpx>(GpxSamples.HTML).format)
        assertEquals(GpxProblem.Format.HTML, fails<GpxProblem.NotGpx>("\n<!DOCTYPE html>\n<html><body>Sign in</body></html>").format)
        assertEquals(GpxProblem.Format.JSON, fails<GpxProblem.NotGpx>("""  {"type":"FeatureCollection"}""").format)
        assertEquals(GpxProblem.Format.NOT_XML, fails<GpxProblem.NotGpx>("lat,lon\n-41,173").format)
        val fit = byteArrayOf(14, 16, 0, 0, 0, 0, 0, 0, '.'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'T'.code.toByte())
        assertEquals(GpxProblem.Format.FIT, ((GpxReader.read(fit) as GpxResult.Failed).problem as GpxProblem.NotGpx).format)
        val zip = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0)
        assertEquals(GpxProblem.Format.ZIP, ((GpxReader.read(zip) as GpxResult.Failed).problem as GpxProblem.NotGpx).format)
        fails<GpxProblem.Empty>("<gpx version=\"1.1\"><metadata><name>x</name></metadata></gpx>")
        fails<GpxProblem.NoUsablePoints>("<gpx><wpt lat=\"x\" lon=\"y\"/></gpx>")
    }

    @Test fun legacyEncodingsAndByteOrderMarksAreRead() {
        val latin = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><gpx><wpt lat=\"-41\" lon=\"173\"><name>Café \u0080</name></wpt></gpx>"
        val bytes = ByteArray(latin.length) { latin[it].code.toByte() }
        assertEquals("Café €", (GpxReader.read(bytes) as GpxResult.Read).file.waypoints.single().name)
        val text = "<gpx><wpt lat=\"-41\" lon=\"173\"><name>Ōhau</name></wpt></gpx>"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.flatMap { listOf((it.code and 0xFF).toByte(), (it.code shr 8).toByte()) }
        assertEquals("Ōhau", (GpxReader.read(utf16) as GpxResult.Read).file.waypoints.single().name)
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.encodeToByteArray()
        assertEquals("Ōhau", (GpxReader.read(bom) as GpxResult.Read).file.waypoints.single().name)
        fails<GpxProblem.Encoding>("<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><gpx/>")
    }

    @Test fun timesParseInTheFormsAppsWrite() {
        val base = GpxTime.parse("2026-02-14T19:02:11Z")!!
        assertEquals(base + 250, GpxTime.parse("2026-02-14T19:02:11.250Z"))
        assertEquals(base, GpxTime.parse("2026-02-15T08:02:11+13:00"))
        assertEquals(base, GpxTime.parse("2026-02-14T19:02:11"))
        assertEquals(base, GpxTime.parse(" 2026-02-14 19:02:11Z "))
        assertEquals(0L, GpxTime.parse("1970-01-01T00:00:00Z"))
        assertNull(GpxTime.parse("2026-02-30T00:00:00Z"))
        assertNull(GpxTime.parse("yesterday"))
    }

    @Test fun numbersAcceptOnlyPlainDecimals() {
        assertEquals(-41.2865, decimal(" -41.2865 "))
        assertEquals(1200.0, decimal("1.2e3"))
        assertEquals(5.0, decimal("+5"))
        for (bad in listOf("", "NaN", "Infinity", "0x1p3", "1d", "12,5", "1e999", "north")) assertNull(decimal(bad), bad)
    }

    @Test fun tooManyTracksFailRatherThanFloodThePreview() {
        val trks = (1..11).joinToString("") { "<trk><trkseg><trkpt lat=\"-41\" lon=\"173.$it\"/><trkpt lat=\"-41.1\" lon=\"173.$it\"/></trkseg></trk>" }
        assertEquals(10, fails<GpxProblem.TooManyLines>("<gpx>$trks</gpx>", GpxLimits(maxLines = 10)).limit)
    }

    @Test fun aFieldCutByTheByteLimitSaysSoAndDropsAHalfReference() {
        val desc = "&#20013;".repeat(3_000)
        val got = ok("<gpx><wpt lat=\"-41\" lon=\"173\"><desc>$desc</desc></wpt></gpx>").waypoints.single().desc!!
        assertTrue(got.endsWith("…"), got.takeLast(12))
        assertTrue(got.dropLast(1).all { it == '\u4E2D' }, "no stray reference text: ${got.takeLast(12)}")
    }

    @Test fun segmentsAndAttributesAreBoundedToo() {
        val segs = (1..6).joinToString("") { "<trkseg><trkpt lat=\"-41\" lon=\"173.$it\"/><trkpt lat=\"-41.1\" lon=\"173.$it\"/></trkseg>" }
        assertEquals(5, fails<GpxProblem.TooManySegments>("<gpx><trk>$segs</trk></gpx>", GpxLimits(maxSegments = 5)).limit)
        val creator = ok("<gpx creator=\"${"x".repeat(100_000)}\"><wpt lat=\"-41\" lon=\"173\"/></gpx>").creator!!
        assertEquals(4_000, creator.length)
        assertTrue(creator.endsWith("…"))
        val bad = fails<GpxProblem.Malformed>("<gpx></${"a".repeat(10_000)}>")
        assertTrue(bad.message.length < 200, bad.message.take(80))
    }

    @Test fun aCutKeepsTextAfterAnEarlierBareAmpersandAndNeverSplitsACharacter() {
        val desc = "Huts & campsites " + "ā".repeat(10_000)
        val got = ok("<gpx><wpt lat=\"-41\" lon=\"173\"><desc>$desc</desc></wpt></gpx>").waypoints.single().desc!!
        assertTrue(got.startsWith("Huts & campsites ā"), got.take(30))
        assertTrue('\uFFFD' !in got)
        assertTrue(got.endsWith("…"))
    }
}
