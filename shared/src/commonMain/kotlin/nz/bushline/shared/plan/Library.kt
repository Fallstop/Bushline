package nz.bushline.shared.plan

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nz.bushline.shared.geo.BoundingBox
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.geo.Polyline

/** A point someone chose to keep. */
@Serializable
data class SavedPlace(
    val id: String,
    val name: String,
    val at: Pt,
    val note: String = "",
    val createdMillis: Long,
)

/** A planned route: the waypoints the user placed and the legs between them, exactly as drawn. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SavedRoute(
    val id: String,
    val name: String,
    val waypoints: List<Pt>,
    val legs: List<Leg>,
    val createdMillis: Long,
    val updatedMillis: Long,
    /** Set when the route came from a file rather than being drawn here. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val imported: ImportedFrom? = null,
) {
    // Worked out once per route: an imported line can have 100,000 points, and lists ask on every recomposition.
    val line: List<LatLon> by lazy { RoutePlanner.line(legs) }
    val length: Double by lazy { legs.sumOf { it.length } }
    val bounds: BoundingBox? by lazy { BoundingBox.around(line) }
    /** Share of the distance that follows a mapped line rather than going cross-country. */
    val followedShare: Double by lazy { if (length <= 0) 0.0 else legs.filter { it.mode == LegMode.FOLLOWS_LINE }.sumOf { it.length } / length }
}

/** Where an imported route came from, as the file itself said. */
@Serializable
data class ImportedFrom(val file: String? = null, val creator: String? = null, val importedMillis: Long)

/** One walked run between gaps; runs are never joined across a gap. */
data class RecordedPoint(val at: LatLon, val wallMillis: Long, val accuracy: Double?)

data class RecordingSummary(
    val id: String,
    val title: String,
    val startedMillis: Long,
    val endedMillis: Long,
    val runs: List<List<RecordedPoint>>,
    val finished: Boolean,
) {
    val distance: Double get() = runs.sumOf { r -> Polyline.length(r.map { it.at }) }
    val fixCount: Int get() = runs.sumOf { it.size }
}

/** A layer the user brought: an XYZ tile service, or an image pinned by its four corners. */
@Serializable
data class UserLayer(
    val id: String,
    val name: String,
    val kind: Kind,
    /** XYZ template with {z}/{x}/{y} for [Kind.TILES]. */
    val url: String? = null,
    /** App-private file for [Kind.IMAGE]. */
    val file: String? = null,
    /** Top-left, top-right, bottom-right, bottom-left, as MapLibre's image source expects. */
    val corners: List<Pt> = emptyList(),
    val opacity: Float = 0.8f,
    val visible: Boolean = true,
) {
    @Serializable enum class Kind { TILES, IMAGE }

    companion object {
        // Both braces escaped: Android's ICU regex rejects a bare '}' that the JVM accepts.
        private val TEMPLATE = Regex("""^https://[^\s/?#]+[^\s]*\{z\}[^\s]*\{x\}[^\s]*\{y\}[^\s]*$""")
        /** HTTPS only, with the three placeholders; anything else is rejected rather than half-working. */
        fun validTileUrl(url: String) = TEMPLATE.matches(url.trim())
    }
}

@Serializable
data class LibraryFile(
    val schemaVersion: Int = 1,
    val places: List<SavedPlace> = emptyList(),
    val routes: List<SavedRoute> = emptyList(),
    val layers: List<UserLayer> = emptyList(),
)

object LibraryCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(f: LibraryFile): String = json.encodeToString(LibraryFile.serializer(), f)
    fun decode(s: String): LibraryFile = json.decodeFromString(LibraryFile.serializer(), s).also { require(it.schemaVersion == 1) }
}
