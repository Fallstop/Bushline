package nz.bushline.shared.elevationpolicy

/**
 * The reviewed extension of [AnchorageAlignmentPolicy] to the national elevation layer: route and
 * GNSS positions (WGS84 by declaration) are used as NZGD2000 query positions with no transformation,
 * which LINZ permits for work coarser than 2 m until 2040. The reviewed area is the mainland, Stewart
 * Island and near-shore islands; the Chathams, subantarctic islands and the antimeridian are outside
 * it and need their own review. Within it, heights exist only where the release publishes cells.
 * See docs/elevation-profiles.md.
 */
object NationalDemPolicy {
    /** Longitude and latitude bounds of the reviewed area, in degrees. */
    const val WEST = 166.0
    const val EAST = 179.0
    const val SOUTH = -47.6
    const val NORTH = -34.0

    fun contains(latitude: Double, longitude: Double) = longitude in WEST..EAST && latitude in SOUTH..NORTH

    const val ID = "nz-dem-hiking-approx-v1"
    const val VERSION = 1
    val EVIDENCE_REVIEWED = PolicyDate(2026, 11, 3)
    val HORIZON_EXCLUSIVE = AnchorageAlignmentPolicy.HORIZON_EXCLUSIVE
    const val EVIDENCE_URL = AnchorageAlignmentPolicy.EVIDENCE_URL
}
