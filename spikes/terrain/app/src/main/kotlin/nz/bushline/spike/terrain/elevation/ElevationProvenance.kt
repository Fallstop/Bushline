package nz.bushline.spike.terrain.elevation

/** What a stored height value is measured from. Horizontal CRS alone (e.g. EPSG:2193) never implies this. */
sealed interface VerticalReference {
    /** Heights above the WGS84 ellipsoid: drawn unchanged by a globe using [NoGeoid]. */
    data object Wgs84Ellipsoidal : VerticalReference

    /** Orthometric heights on a named datum; drawing needs that datum's geoid/relationship grid. */
    data class Orthometric(val datumName: String, val geoidModelName: String?) : VerticalReference

    /** Source metadata has not established the datum. Must not be rendered as absolute terrain. */
    data object Unknown : VerticalReference
}

/**
 * Source-provenance seam: every height grid carries where it came from and what its numbers mean, so a real
 * dataset can replace the synthetic fixture without silently changing conventions.
 */
data class ElevationProvenance(
    val sourceId: String,
    val description: String,
    val isSynthetic: Boolean,
    val licence: String,
    val attribution: String?,
    /** Horizontal CRS of the grid posts as served to the renderer (not necessarily the source CRS). */
    val horizontalCrs: String,
    val verticalReference: VerticalReference,
    val units: String = "metre",
    val nodataPolicy: String = "NaN posts; cells touching NaN report no elevation",
)
