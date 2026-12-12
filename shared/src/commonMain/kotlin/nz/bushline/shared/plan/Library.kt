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
    @EncodeDefault(EncodeDefault.Mode.NEVER) val imported: ImportedFrom? = null,
    /** Only named waypoints take space. Older routes did not store the drawing mode. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val pointNames: Map<Int, String> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val follow: Boolean? = null,
    /** A large route in the Library index. Open the archive before drawing, editing or exporting. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val archive: RouteArchive? = null,
    /** Explicit exceptions survive a global drawing-mode change, even when a path was unavailable. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val legModes: Map<Int, Boolean> = emptyMap(),
    /** A saved copy can still open its DOC guide and current alerts, even when geometry is archived. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val guideId: String? = null,
) {
    init {
        require(archive == null || legs.isEmpty())
        require(legModes.keys.all { it in 0 until waypoints.lastIndex })
    }
    // Worked out once per route: an imported line can have 100,000 points, and lists ask on every recomposition.
    val line: List<LatLon> by lazy { check(archive == null); RoutePlanner.line(legs) }
    val parts: List<List<LatLon>> by lazy {
        check(archive == null)
        val split = RoutePlanner.parts(legs)
        if (split.size == 1) listOf(line) else split.map(RoutePlanner::line)
    }
    val length: Double by lazy { archive?.length ?: RoutePlanner.length(legs) }
    val bounds: BoundingBox? by lazy { archive?.let { BoundingBox.of(it.box) } ?: BoundingBox.around(line) }
    /** Share of the distance that follows a mapped line rather than going cross-country. */
    val followedShare: Double by lazy { archive?.followedShare ?: if (length <= 0) 0.0 else legs.sumOf { it.followedMetres } / length }
}

/**
 * Immutable route geometry in a separate file. The small outline is only for sorting the Library by
 * proximity. Length, followed share and bounds are measured on the exact, complete route at save time.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RouteArchive(
    val sha256: String, val bytes: Long, val length: Double, val followedShare: Double,
    val box: List<Double>, val outline: List<List<Pt>>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val importedKeys: List<Long> = emptyList(),
) {
    init {
        require(sha256.length == 64 && sha256.all { it in 'a'..'f' || it in '0'..'9' })
        require(bytes > 0 && length.isFinite() && length >= 0 && followedShare.isFinite())
        BoundingBox.of(box)
    }
}

/** Where an imported route came from, as the file itself said. */
@Serializable
data class ImportedFrom(val file: String? = null, val creator: String? = null, val importedMillis: Long)

/** One walked run between gaps; runs are never joined across a gap. */
data class RecordedPoint(val at: LatLon, val wallMillis: Long, val accuracy: Double?)

/** A regenerable Library entry for a recorded walk. The outline is for list proximity only.
 * Drawing, elevation and exchange always use the original journal. */
data class RecordingIndex(
    val bytes: Long,
    val modified: Long,
    val distance: Double,
    val bounds: BoundingBox,
    val fixCount: Int,
    val runCount: Int,
    val outline: List<List<LatLon>>,
)

data class RecordingSummary(
    val id: String,
    val title: String,
    val startedMillis: Long,
    val endedMillis: Long,
    val runs: List<List<RecordedPoint>>,
    val finished: Boolean,
    val index: RecordingIndex? = null,
) {
    init { require(index == null || runs.isEmpty()) }
    /** Read-only views, so even a day-long recording doesn't need a copy for the map and Library. */
    val lines: List<List<LatLon>> by lazy {
        check(index == null) { "Open the walk before reading positions" }
        runs.map { run ->
            object : AbstractList<LatLon>() {
                override val size get() = run.size
                override fun get(index: Int) = run[index].at
            }
        }
    }
    val distance: Double by lazy { index?.distance ?: Polyline.partsLength(lines) }
    val bounds: BoundingBox? by lazy { index?.bounds ?: BoundingBox.around(lines.asSequence().flatten().asIterable()) }
    val fixCount: Int get() = index?.fixCount ?: runs.sumOf { it.size }
    val runCount: Int get() = index?.runCount ?: runs.size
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
    fun decode(s: String): LibraryFile = json.decodeFromString(LibraryFile.serializer(), s).also { f ->
        require(f.schemaVersion == if (f.routes.any { it.archive != null }) 2 else 1)
    }
}
