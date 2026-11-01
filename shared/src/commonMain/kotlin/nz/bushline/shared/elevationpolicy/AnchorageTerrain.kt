package nz.bushline.shared.elevationpolicy

import nz.bushline.shared.elevation.ElevationGridSpec
import nz.bushline.shared.elevation.ElevationProvenance

/** Trusted release contract; manifests cannot increase these sizes or select another candidate. */
object AnchorageTerrain {
    const val REVISION = "anchorage-terrain-2026.11.01.1"
    const val GRID_ID = "nzvd2016-501-dm"
    const val HEIGHT_HASH = "ec30cda6c292783ad0d5824b6c92ddb8d2e325626c54d0e69d3c1c1dcd284b02"
    const val MASK_HASH = "d87e30e10aa7f1884ff80abacfa7c90a0691b7ee3ccee3784b70a2383d2e8677"
    const val HEIGHT_BYTES = 65_688
    const val MASK_BYTES = 406
    const val DECODED_HEIGHT_BYTES = 502_002
    const val DECODED_MASK_BYTES = 31_376
    const val VALID_POSTS = 99_828
    val spec = ElevationGridSpec(501, 501, 173.0, -41.02, 173.10, -40.92, 0.1)
    const val ATTRIBUTION = "Tasman District Council; LiDAR produced by Aerial Surveys, hosted/processed by Toitū Te Whenua LINZ. CC BY 4.0. NZ capture 7–17 August 2023."
    const val CHANGES = "Bounded crops, native DEM post sampling, conservative validity erosion, quantization/gzip; imagery overview selection, reprojection, nearest resampling, PNG and terrain-support masking."
    const val LICENCE = "https://creativecommons.org/licenses/by/4.0/"
    val provenance = ElevationProvenance(
        REVISION, GRID_ID,
        "https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json",
        ATTRIBUTION, LICENCE, "2023-08-07/2023-08-17 Pacific/Auckland",
        "$CHANGES Default DEM: 34 m conservative nodata erosion; decimetre quantization.",
        HEIGHT_HASH, MASK_HASH,
    )

    fun contains(longitude: Double, latitude: Double): Boolean =
        longitude in spec.west..spec.east && latitude in spec.south..spec.north
}
