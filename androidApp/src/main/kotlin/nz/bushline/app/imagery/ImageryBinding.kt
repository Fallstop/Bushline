package nz.bushline.app.imagery

/**
 * Which imagery archives this build will draw. As with the map packs' RenderBinding, matching
 * formats are not enough: only archives that passed the on-device render test are accepted.
 */
object ImageryBinding {
    /** Anchorage aerial, revision anchorage-aerial-2026.11.01.1 (tooling/native-imagery). */
    val TESTED: Set<String> = setOf("85c8ad39fd38298e6550e7162e9748ce60d00ea71b3c3dc418e93f1ce6b8c1fb")

    fun problem(m: ImageryManifest, tested: Set<String> = TESTED): String? = when {
        m.component.format != "pmtiles" -> "imagery is not a PMTiles archive"
        m.tileType != "avif" || m.tileCompression != "none" -> "imagery tiles are not uncompressed AVIF"
        m.component.tileSize != m.styleTileSize * 2 -> "imagery tiles are not @2x for their style tile size"
        m.sha256 !in tested -> "this imagery has not been tested with this version of Bushline"
        else -> null
    }

    fun archiveProblem(h: PmTilesIndex.Header, m: ImageryManifest): String? = when {
        h.tileType != PmTilesIndex.TILE_TYPE_AVIF -> "the archive header does not declare AVIF tiles"
        h.tileCompression != 1 -> "the archive's tiles are compressed"
        h.minZoom != m.minZoom || h.maxZoom != m.maxZoom -> "the archive's zoom range differs from its manifest"
        else -> null
    }
}
