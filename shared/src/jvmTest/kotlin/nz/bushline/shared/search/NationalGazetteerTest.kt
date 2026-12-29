package nz.bushline.shared.search

import nz.bushline.shared.geo.LatLon
import java.io.File
import kotlin.system.measureNanoTime
import kotlin.test.*

class NationalGazetteerTest {
    @Test fun pinnedNzgbSnapshot() {
        val file = File(System.getProperty("bushline.repoRoot"), "data/gazetteer/out/2026-11-04/places.geojson")
        if (!file.isFile) return
        val index = Gazetteer.build(file.readBytes(), 45_646)
        val here = LatLon(-38.683, 176.069)
        assertEquals("Town", index.search("Taupo", here).first().place.kind)
        assertTrue(index.search("Wanganui", here).any { it.place.name == "Whanganui" })
        assertTrue(index.search("mount cook", here).any { it.place.name.startsWith("Aoraki") })
        assertEquals("Mount Tasman", index.search("Mt Tasman", here).single().place.name)
        val queries = listOf("t", "ta", "tau", "taup", "taupo", "wanganui", "maunga", "mount cook", "aoraki", "zzzzzz")
        repeat(3) { queries.forEach { index.search(it, here) } }
        val timings = List(10) { queries.map { q -> measureNanoTime { index.search(q, here) } } }.flatten().sorted()
        println("National Gazetteer, ${index.size} features. JVM search median ${timings[50] / 1e6} ms, p95 ${timings[95] / 1e6} ms")
    }
}
