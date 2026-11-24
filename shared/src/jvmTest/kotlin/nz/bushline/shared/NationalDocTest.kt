package nz.bushline.shared

import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.doc.TreeDocFeatures
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Parses the national DOC snapshot, checks it against the JSON-tree parser it replaced and reports JVM parse times.
 * Opt-in: BUSHLINE_DOC_DIR=<dir with doc-{tracks,huts,campsites}.geojson> [BUSHLINE_DOC_COUNTS=tracks,huts,campsites].
 */
class NationalDocTest {
    @Test fun nationalSnapshotParses() {
        val dir = File(System.getenv("BUSHLINE_DOC_DIR") ?: return println("SKIP: BUSHLINE_DOC_DIR not set"))
        val names = listOf("tracks", "huts", "campsites")
        // Read each time, as the app reads them at launch.
        fun parse() = Triple(DocFeatures.parseTracks(File(dir, "doc-tracks.geojson").readBytes()),
            DocFeatures.parseHuts(File(dir, "doc-huts.geojson").readBytes()), DocFeatures.parseCampsites(File(dir, "doc-campsites.geojson").readBytes()))
        fun tree() = names.associateWith { File(dir, "doc-$it.geojson").readText() }.let { texts ->
            Triple(TreeDocFeatures.parseTracks(texts.getValue("tracks")), TreeDocFeatures.parsePoints(texts.getValue("huts"), "Unnamed hut"),
                TreeDocFeatures.parsePoints(texts.getValue("campsites"), "Unnamed campsite"))
        }
        fun <T> timed(runs: Int, block: () -> T): Pair<List<Double>, T> {
            var last = block()
            repeat(2) { last = block() }
            return (1..runs).map { val start = System.nanoTime(); last = block(); (System.nanoTime() - start) / 1e6 }.sorted() to last
        }
        val coldStart = System.nanoTime(); parse(); val cold = (System.nanoTime() - coldStart) / 1e6
        val (ms, parsed) = timed(10, ::parse)
        val (treeMs, reference) = timed(5, ::tree)
        assertEquals(reference, parsed, "the byte reader and the JSON tree disagree on the national files")
        val (tracks, huts, campsites) = parsed
        System.getenv("BUSHLINE_DOC_COUNTS")?.split(",")?.map { it.toInt() }?.let {
            assertEquals(it, listOf(tracks.size, huts.size, campsites.size))
        }
        assertTrue(tracks.all { t -> t.parts.all { it.size >= 2 } })
        val vertices = tracks.sumOf { t -> t.parts.sumOf { it.size } }
        println("national DOC: ${tracks.size} tracks ($vertices vertices), ${huts.size} huts, ${campsites.size} campsites; " +
            "first parse ${"%.1f".format(cold)} ms, then median ${"%.1f".format(ms[ms.size / 2])} ms, min ${"%.1f".format(ms.first())} ms, max ${"%.1f".format(ms.last())} ms over ${ms.size} warm runs; " +
            "through a JSON tree, as before: median ${"%.1f".format(treeMs[treeMs.size / 2])} ms over ${treeMs.size}")
    }

    /** Builds the planning network over every national track part, as the app does, and reports the joins. */
    @Test fun nationalTrackGraph() {
        val dir = File(System.getenv("BUSHLINE_DOC_DIR") ?: return println("SKIP: BUSHLINE_DOC_DIR not set"))
        val tracks = DocFeatures.parseTracks(File(dir, "doc-tracks.geojson").readBytes())
        val lines = tracks.flatMap { t -> t.parts.mapIndexed { i, p -> nz.bushline.shared.plan.Snappable("${t.id}#$i", t.name, p) } }
        val ms = (1..3).map { val start = System.nanoTime(); val g = nz.bushline.shared.plan.LineGraph(lines); ((System.nanoTime() - start) / 1e6) to g }
        println("national graph: ${lines.size} parts; T junctions onto segment middles: ${ms.last().second.junctionCount}; " +
            "build ${ms.joinToString { "%.0f".format(it.first) }} ms")
    }
}
