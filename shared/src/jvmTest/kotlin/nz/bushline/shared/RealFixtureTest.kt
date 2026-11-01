package nz.bushline.shared

import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.pack.ManifestValidator
import nz.bushline.shared.pack.PackManifest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Exercises the parsers on the real Anchorage fixture when the checkout has it; skips otherwise. */
class RealFixtureTest {
    private val root = File(System.getProperty("bushline.repoRoot") ?: ".")
    private val manifestFile = File(root, "data/anchorage/manifest.json")

    @Test fun realManifestValidatesAndDocObjectsParse() {
        if (!manifestFile.exists()) return println("SKIP: ${manifestFile.path} not present")
        val m = PackManifest.parse(manifestFile.readText())
        assertTrue(ManifestValidator.validate(m, setOf("vector", "topo", "doc-tracks", "doc-huts")).isEmpty())
        assertEquals(m.totalComponentBytes, m.components.sumOf { it.bytes })
        val tracks = File(root, m.component("doc-tracks")!!.localPath)
        val huts = File(root, m.component("doc-huts")!!.localPath)
        if (!tracks.exists() || !huts.exists()) return println("SKIP: fixture objects not present")
        val parsed = DocFeatures.parseTracks(tracks.readText())
        assertEquals(m.component("doc-tracks")!!.featureCount, parsed.size)
        assertTrue(parsed.all { t -> t.parts.flatten().all { it in m.bounds.expandedBy(1e-6) } })
        assertTrue(DocFeatures.parseHuts(huts.readText()).any { it.name == "Anchorage Hut" })
    }
}
