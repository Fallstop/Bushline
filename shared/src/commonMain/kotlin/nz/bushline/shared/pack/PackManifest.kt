package nz.bushline.shared.pack

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nz.bushline.shared.geo.BoundingBox

/** Local pack contract written by tooling/maps (manifestVersion 1). Unknown fields are ignored. */
@Serializable
data class PackManifest(
    val manifestVersion: Int,
    val packId: String,
    val revision: String,
    val coverageLabel: String,
    val bbox: List<Double>,
    val routeComplete: Boolean = false,
    val integrationReady: Boolean = false,
    val readiness: String = "",
    val components: List<PackComponent>,
    val totalComponentBytes: Long? = null,
    val sources: List<PackSource> = emptyList(),
    val missingCoverage: List<String> = emptyList(),
) {
    val bounds: BoundingBox get() = BoundingBox.of(bbox)

    fun component(id: String): PackComponent? = components.firstOrNull { it.id == id }

    /** Sources credited by at least one component, in manifest order. */
    fun sourcesFor(component: PackComponent): List<PackSource> = sources.filter { it.id in component.sourceIds }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): PackManifest = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class PackComponent(
    val id: String,
    val localPath: String,
    val bytes: Long,
    val sha256: String,
    val format: String,
    val codec: String? = null,
    val minZoom: Int? = null,
    val maxZoom: Int? = null,
    val tileSize: Int? = null,
    val schema: String? = null,
    val schemaVersion: String? = null,
    val sourceLayers: List<String> = emptyList(),
    val sourceIds: List<String> = emptyList(),
    val featureCount: Int? = null,
) {
    /** Content-addressed name used for the installed copy, independent of repository layout. */
    val fileName: String get() = "$sha256.${extension()}"

    private fun extension() = when (format) {
        "pmtiles" -> "pmtiles"
        "geojson" -> "geojson"
        "json" -> "json"
        "text" -> "txt"
        else -> "bin"
    }
}

@Serializable
data class PackSource(
    val id: String,
    val attribution: String,
    val licence: String? = null,
    @SerialName("licenceUrl") val licenceUrl: String? = null,
    val url: String? = null,
    val changes: String? = null,
)

sealed interface ManifestProblem {
    data class UnsupportedVersion(val version: Int) : ManifestProblem
    data class BadChecksum(val componentId: String) : ManifestProblem
    data class BadSize(val componentId: String) : ManifestProblem
    data class MissingComponent(val componentId: String) : ManifestProblem
    data class UnknownSource(val componentId: String, val sourceId: String) : ManifestProblem
    data class BadZoomRange(val componentId: String) : ManifestProblem
}

object ManifestValidator {
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun validate(m: PackManifest, required: Set<String> = emptySet()): List<ManifestProblem> = buildList {
        if (m.manifestVersion != 1) add(ManifestProblem.UnsupportedVersion(m.manifestVersion))
        val sourceIds = m.sources.map { it.id }.toSet()
        for (c in m.components) {
            if (!SHA256.matches(c.sha256)) add(ManifestProblem.BadChecksum(c.id))
            if (c.bytes <= 0) add(ManifestProblem.BadSize(c.id))
            if (c.minZoom != null && c.maxZoom != null && c.minZoom > c.maxZoom) add(ManifestProblem.BadZoomRange(c.id))
            c.sourceIds.filterNot { it in sourceIds }.forEach { add(ManifestProblem.UnknownSource(c.id, it)) }
        }
        required.filterNot { id -> m.components.any { it.id == id } }.forEach { add(ManifestProblem.MissingComponent(it)) }
    }
}
