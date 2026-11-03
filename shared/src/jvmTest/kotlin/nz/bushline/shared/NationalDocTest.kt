package nz.bushline.shared

import nz.bushline.shared.doc.DocFeatures
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parses the national DOC snapshot and reports JVM parse times.
 * Opt-in: BUSHLINE_DOC_DIR=<dir with doc-{tracks,huts,campsites}.geojson> [BUSHLINE_DOC_COUNTS=tracks,huts,campsites].
 */
class NationalDocTest {
    @Test fun nationalSnapshotParses() {
        val dir = File(System.getenv("BUSHLINE_DOC_DIR") ?: return println("SKIP: BUSHLINE_DOC_DIR not set"))
        val texts = listOf("tracks", "huts", "campsites").associateWith { File(dir, "doc-$it.geojson").readText() }
        fun parse() = Triple(DocFeatures.parseTracks(texts.getValue("tracks")), DocFeatures.parseHuts(texts.getValue("huts")),
            DocFeatures.parseCampsites(texts.getValue("campsites")))
        val coldStart = System.nanoTime(); parse(); val cold = (System.nanoTime() - coldStart) / 1e6
        repeat(2) { parse() }
        val runs = (1..10).map {
            val start = System.nanoTime(); val r = parse(); (System.nanoTime() - start) / 1e6 to r
        }
        val (tracks, huts, campsites) = runs.last().second
        System.getenv("BUSHLINE_DOC_COUNTS")?.split(",")?.map { it.toInt() }?.let {
            assertEquals(it, listOf(tracks.size, huts.size, campsites.size))
        }
        assertTrue(tracks.all { t -> t.parts.all { it.size >= 2 } })
        val ms = runs.map { it.first }.sorted()
        val vertices = tracks.sumOf { t -> t.parts.sumOf { it.size } }
        println("national DOC: ${tracks.size} tracks ($vertices vertices), ${huts.size} huts, ${campsites.size} campsites; " +
            "first parse ${"%.1f".format(cold)} ms, then median ${"%.1f".format(ms[ms.size / 2])} ms, min ${"%.1f".format(ms.first())} ms, max ${"%.1f".format(ms.last())} ms over ${ms.size} warm runs")
    }
}
