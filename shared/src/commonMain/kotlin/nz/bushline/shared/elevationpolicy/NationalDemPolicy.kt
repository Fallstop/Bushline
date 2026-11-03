package nz.bushline.shared.elevationpolicy

/**
 * The reviewed extension of [AnchorageAlignmentPolicy] to the national elevation layer: route and
 * GNSS positions (WGS84 by declaration) are used as NZGD2000 query positions with no transformation,
 * which LINZ permits for work coarser than 2 m until 2040. The area is exactly the cells the verified
 * release publishes, so the Chathams and anything across the antimeridian are outside it.
 * See docs/elevation-profiles.md.
 */
object NationalDemPolicy {
    const val ID = "nz-dem-hiking-approx-v1"
    const val VERSION = 1
    val EVIDENCE_REVIEWED = PolicyDate(2026, 11, 3)
    val HORIZON_EXCLUSIVE = AnchorageAlignmentPolicy.HORIZON_EXCLUSIVE
    const val EVIDENCE_URL = AnchorageAlignmentPolicy.EVIDENCE_URL
}
