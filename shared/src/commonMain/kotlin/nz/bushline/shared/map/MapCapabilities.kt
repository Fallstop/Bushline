package nz.bushline.shared.map

/**
 * What the pinned renderer can honestly do. MapLibre Native Android 13.7.1 has no DEM terrain
 * mesh (docs/terrain-options.md), so pitch or hillshade must never be presented as 3D terrain.
 */
data class MapCapabilities(
    val supportsDemTerrain: Boolean = false,
    val supportsPmtiles: Boolean = true,
    val supportsHeadingUp: Boolean = false,
    val hasLivePosition: Boolean = false,
)
