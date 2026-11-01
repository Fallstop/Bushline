package nz.bushline.app.pack

import nz.bushline.shared.pack.PackManifest
import org.junit.Assert.*
import org.junit.Test

class RenderBindingTest {
    private fun manifest(vararg overrides: Pair<String, String>, hashes: List<String> = RenderBinding.TESTED_RENDER_SETS.single().toList()): PackManifest {
        val o = overrides.toMap()
        fun c(id: String, sha: String, body: String) = """{"id":"$id","localPath":"x","bytes":1,"sha256":"$sha",${o[id] ?: body}}"""
        return PackManifest.parse("""{"manifestVersion":1,"packId":"p","revision":"r","coverageLabel":"x","bbox":[0,0,1,1],"integrationReady":false,"components":[
            ${c("vector", hashes[0], "\"format\":\"pmtiles\",\"codec\":\"mvt\",\"schema\":\"protomaps-basemap-v4\",\"schemaVersion\":\"4.15.2\"")},
            ${c("topo", hashes[1], "\"format\":\"pmtiles\",\"codec\":\"png\",\"tileSize\":256")},
            ${c("doc-tracks", hashes[2], "\"format\":\"geojson\",\"schema\":\"bushline-doc-asset-v1\"")},
            ${c("doc-huts", hashes[3], "\"format\":\"geojson\",\"schema\":\"bushline-doc-asset-v1\"")},
            ${c("attribution", "f".repeat(64), "\"format\":\"text\"")}]}""")
    }
    private val allAssets: (String) -> Boolean = { true }

    @Test fun exactTestedComponentsRenderEvenThoughPublisherSaysNotReady() {
        val m = manifest()
        assertFalse(m.integrationReady)
        assertEquals(Readiness.READY, RenderBinding.evaluate(m, allAssets))
    }

    @Test fun matchingFormatsWithUntestedBytesAreNotAssumedRenderable() {
        val r = RenderBinding.evaluate(manifest(hashes = List(4) { "${it}".repeat(64) }), allAssets)
        assertFalse(r.renderable)
        assertTrue(r.problems.single().contains("not been tested"))
    }

    @Test fun wrongSchemaOrMissingGlyphsAreReported() {
        val r = RenderBinding.evaluate(manifest("vector" to "\"format\":\"pmtiles\",\"codec\":\"mvt\",\"schema\":\"openmaptiles\",\"schemaVersion\":\"3.15\""),
            { !it.contains("Italic") })
        assertFalse(r.renderable)
        assertTrue(r.problems.any { it.contains("Protomaps") })
        assertTrue(r.problems.any { it.contains("Noto Sans Italic") })
    }
}
