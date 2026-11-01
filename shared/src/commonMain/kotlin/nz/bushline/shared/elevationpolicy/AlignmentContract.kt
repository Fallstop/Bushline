package nz.bushline.shared.elevationpolicy

/** Supplied by the caller in Pacific/Auckland, never read from a hidden clock. */
data class PolicyDate(val year: Int, val month: Int, val day: Int) : Comparable<PolicyDate> {
    init {
        require(year in 1..9999 && month in 1..12)
        val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        val days = when (month) { 2 -> if (leap) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
        require(day in 1..days)
    }
    override fun compareTo(other: PolicyDate): Int =
        (year * 10000 + month * 100 + day).compareTo(other.year * 10000 + other.month * 100 + other.day)
}

enum class SourceKind { DOC_OUT_SR_4326, OSM, MAP_SELECTION, GNSS, DOCUMENTED_GEOMETRY, UNKNOWN }
enum class SourceFrame { WGS84_EPSG4326, APP_WGS84_CONVENTION, VERIFIED_NZGD2000, UNKNOWN, NZGD1949, PROJECTED }
enum class CoordinateAxes { LONGITUDE_LATITUDE, LATITUDE_LONGITUDE, EASTING_NORTHING }
enum class CoordinateUnits { DEGREES, METRES, UNKNOWN }
enum class PartDirection { SOURCE_ORDER, REVERSED }
enum class TerrainPurpose { HIKING_TERRAIN_PROFILE, HIKING_TERRAIN_POINT }

internal fun boundedText(value: String) { require(value.isNotBlank() && value.length <= 2048) }

data class CoordinateEpoch(val decimalYear: Double, val origin: String, val precision: String) {
    init { require(decimalYear.isFinite()); boundedText(origin); boundedText(precision) }
}

/** Dates are evidence only. None is used to infer a coordinate epoch or realisation. */
data class SourceIdentity(
    val kind: SourceKind,
    val id: String,
    val revision: String,
    val part: String,
    val frame: SourceFrame,
    val frameEvidence: String?,
    val axes: CoordinateAxes = CoordinateAxes.LONGITUDE_LATITUDE,
    val units: CoordinateUnits = CoordinateUnits.DEGREES,
    val direction: PartDirection = PartDirection.SOURCE_ORDER,
    val epoch: CoordinateEpoch? = null,
    val realisation: String? = null,
    val realisationEvidence: String? = null,
    val accuracyEvidence: String? = null,
    val heightReference: String? = null,
    val sourceCaptureInterval: String? = null,
    val sourceEditTime: String? = null,
    val acquisitionTime: String? = null,
    val fixTime: String? = null,
) {
    init {
        listOf(id, revision, part).forEach(::boundedText)
        listOfNotNull(frameEvidence, realisation, realisationEvidence, accuracyEvidence, heightReference,
            sourceCaptureInterval, sourceEditTime, acquisitionTime, fixTime).forEach(::boundedText)
        require(realisation == null || realisationEvidence != null)
    }
}

/** Original axis values and height; the adapter never transforms or substitutes the height. */
data class SourceCoordinate(val first: Double, val second: Double, val height: Double? = null)

sealed interface HorizontalPolicy {
    data object RequireDocumentedFrame : HorizontalPolicy
    data class ApproximateHorizontalAlignment(
        val policyId: String,
        val purpose: TerrainPurpose,
        val acceptUnquantifiedAlignment: Boolean,
    ) : HorizontalPolicy
}

object AnchorageAlignmentPolicy {
    const val ID = "anchorage-hiking-approx-v1"
    const val VERSION = 1
    val EVIDENCE_REVIEWED = PolicyDate(2026, 11, 1)
    val HORIZON_EXCLUSIVE = PolicyDate(2040, 1, 1)
    const val EVIDENCE_URL = "https://www.linz.govt.nz/guidance/geodetic-system/understanding-coordinate-conversions/geodetic-datum-conversions/transformations-between-wgs84-and-nzgd2000"
}

/** Release/pack state is injected; an offline installation cannot discover subsequent events. */
data class PolicyContext(
    val aucklandDate: PolicyDate,
    val version: Int,
    val revoked: Boolean,
    val revocationRevision: String,
) {
    init { boundedText(revocationRevision) }
}

enum class AlignmentOperation { VERIFIED_SAME_FRAME, IDENTITY_DISPLAY_ASSUMPTION }
enum class AdapterFailure {
    DATUM_POLICY_REQUIRED, INVALID_SOURCE, INVALID_COORDINATE, OUTSIDE_POLICY_AREA,
    POLICY_VERSION, POLICY_REVOKED, POLICY_DATE, COORDINATE_EPOCH, PURPOSE_MISMATCH,
    ROUTE_LIMIT,
}

sealed interface AdapterResult<out T> {
    data class Success<T>(val value: T) : AdapterResult<T>
    data class Failure(val reason: AdapterFailure) : AdapterResult<Nothing>
}
