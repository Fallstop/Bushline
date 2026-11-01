package nz.bushline.app.pack

import nz.bushline.shared.pack.PackComponent
import nz.bushline.shared.pack.PackManifest

/** Whether this app build can draw a pack with its bundled Alidade style, glyphs and MapLibre 13.7.1. */
data class Readiness(val renderable: Boolean, val problems: List<String>) {
    companion object { val READY = Readiness(true, emptyList()) }
}

/**
 * The app's own renderer binding. It is decided here, from the components and bundled assets,
 * never from the publisher's `integrationReady`, which only describes the publisher's pipeline.
 * Bytes passing SHA-256 make a pack *stored*; only this check makes it *renderable*.
 */
object RenderBinding {
    private const val DOC_SCHEMA = "bushline-doc-asset-v1"
    val FONTS = listOf("Noto Sans Regular", "Noto Sans Medium", "Noto Sans Italic")
    val GLYPH_RANGES = listOf("0-255", "256-511", "8192-8447")
    const val STYLE_ASSET = "style/alidade.json"

    /**
     * Render inputs (vector, topo, DOC tracks, DOC huts) that passed the cold offline render tests
     * with this style. A pack with matching formats but other bytes is not assumed to render.
     */
    val TESTED_RENDER_SETS: Set<Set<String>> = setOf(
        setOf(
            "bd81057e7754c7dfbe4863e2836f24b5234cb32c6f0e9c9618c61b80b3b1ff49",
            "af5fdb97425be2f746f32fc150e01dc5c709d9442980826758133b92d439a288",
            "98eebbd7db5243e057cb0fbe91592ec5ef5f6ef9d18085f1a9d02891dec72465",
            "727db1d7ef8c1646d40a7b6a3e19bd8a4d25e6f8091ed86890c206c52320c762",
        ),
    )

    private val requirements: Map<String, (PackComponent) -> String?> = mapOf(
        "vector" to { c ->
            when {
                c.format != "pmtiles" || c.codec != "mvt" -> "vector basemap is not MVT PMTiles"
                c.schema != "protomaps-basemap-v4" || c.schemaVersion?.startsWith("4.") != true -> "vector schema ${c.schema} ${c.schemaVersion} is not Protomaps v4"
                else -> null
            }
        },
        "topo" to { c -> if (c.format != "pmtiles" || c.codec != "png" || c.tileSize != 256) "Topo50 raster is not 256 px PNG PMTiles" else null },
        "doc-tracks" to { c -> if (c.format != "geojson" || c.schema != DOC_SCHEMA) "DOC tracks are not $DOC_SCHEMA GeoJSON" else null },
        "doc-huts" to { c -> if (c.format != "geojson" || c.schema != DOC_SCHEMA) "DOC huts are not $DOC_SCHEMA GeoJSON" else null },
        "attribution" to { c -> if (c.format != "text") "credits are not plain text" else null },
    )

    fun evaluate(manifest: PackManifest, assetExists: (String) -> Boolean): Readiness {
        val problems = mutableListOf<String>()
        if (!assetExists(STYLE_ASSET)) problems += "the bundled map style is missing"
        FONTS.forEach { font ->
            if (GLYPH_RANGES.any { !assetExists("glyphs/$font/$it.pbf") }) problems += "label glyphs for $font are missing"
        }
        for ((id, check) in requirements) {
            val c = manifest.component(id)
            if (c == null) problems += "no $id component" else check(c)?.let { problems += it }
        }
        if (problems.isEmpty()) {
            val inputs = listOf("vector", "topo", "doc-tracks", "doc-huts").map { manifest.component(it)!!.sha256 }.toSet()
            if (inputs !in TESTED_RENDER_SETS) problems += "this pack's map data has not been tested with this version of Bushline"
        }
        return if (problems.isEmpty()) Readiness.READY else Readiness(false, problems)
    }
}
