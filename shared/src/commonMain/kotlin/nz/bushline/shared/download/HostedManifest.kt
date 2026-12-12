package nz.bushline.shared.download

import kotlinx.serialization.json.*
import nz.bushline.shared.pack.ManifestValidator
import nz.bushline.shared.pack.PackManifest
import nz.bushline.shared.tileapi.TileLayer
import nz.bushline.shared.tileapi.TileWindow
import nz.bushline.shared.tileapi.TileSlice
import nz.bushline.shared.tileapi.TileReceipt
import nz.bushline.shared.tileapi.Tile

const val METADATA_LIMIT = 256 * 1024
const val OBJECT_LIMIT = 64L * 1024 * 1024 * 1024
private val identityPattern = Regex("[a-z0-9][a-z0-9._-]{0,95}")
private val hashPattern = Regex("[0-9a-f]{64}")
private val extensions = setOf("pmtiles", "geojson", "json", "txt", "png", "webp", "pbf")

fun requireIdentity(value: String) {
    require(identityPattern.matches(value) && value != "." && value != "..") { "Unsafe identity" }
}
fun requireHash(value: String) { require(hashPattern.matches(value)) { "Invalid SHA-256" } }

private val tilePath = Regex("/v1/r/([a-z0-9][a-z0-9._-]{0,63})/t/([a-z]{1,12})/([0-9]{1,2})/([0-9]{1,6})/([0-9]{1,6})")
private fun tileLayer(url: String): TileLayer? {
    val (release, id, z, x, y) = tilePath.matchEntire(url)?.destructured ?: return null
    val layer = TileLayer.entries.find { it.id == id } ?: return null
    return layer.takeIf { url == it.path(release, Tile(z.toInt(), x.toInt(), y.toInt())) }
}

data class ObjectRef(val url: String, val sha256: String, val bytes: Long, val slice: TileSlice? = null) {
    val tileLayer = tileLayer(url)
    init {
        requireHash(sha256)
        if (slice != null) require(tileLayer != null && slice.archive.bytes <= OBJECT_LIMIT && slice.fits(bytes))
        require(bytes in 1..OBJECT_LIMIT && (tileLayer == null || bytes <= TileWindow.MAX_BYTES)) { "Invalid object size" }
        require(extensions.any { url == "/objects/$sha256.$it" } || url == "/v1/o/$sha256.pmtiles" || tileLayer != null) { "Invalid object URL" }
    }
    val etag: String get() = "\"sha256-$sha256\""
}

data class HostedComponent(val id: String, val format: String, val objectRef: ObjectRef)

/** The unmodified verified release envelope shared by local area receipts. Never a remote URL. */
class AreaRelease(val hash: String, val bytes: ByteArray) {
    init {
        requireHash(hash)
        require(bytes.size in 1..MAX_BYTES)
    }
    companion object { const val MAX_BYTES = 64 * 1024 * 1024 }
}

/** Parsing never discards provenance, coverage, dependency or future metadata fields. */
class HostedManifest private constructor(
    val packId: String,
    val revision: String,
    val components: List<HostedComponent>,
    val originalJson: String,
    private val inlineSource: String?,
    val fixtureManifestSha256: String,
    val publisherIntegrationReady: Boolean,
    val dependenciesComplete: Boolean,
    val areaRelease: AreaRelease? = null,
    val tiles: List<TileReceipt> = emptyList(),
    /** Local map receipts can serve individual verified components independently. */
    val isArea: Boolean = false,
) {
    val sourceManifestJson: String get() = inlineSource ?: requireNotNull(areaRelease).bytes.decodeToString(throwOnInvalidSequence = true)
    val totalUniqueBytes: Long get() = components.distinctBy { it.objectRef.sha256 }.sumOf { it.objectRef.bytes }
    // Storage validation cannot prove renderer, codec, style, glyph or sprite compatibility.
    val nativeRenderReady: Boolean get() = false

    fun fixtureProjection(): PackManifest = PackManifest.parse(sourceManifestJson)

    companion object {
        fun area(id: String, revision: String, objects: List<nz.bushline.shared.tileapi.Blob>, metadata: String = "",
                 release: AreaRelease? = null, tiles: List<TileReceipt> = emptyList()): HostedManifest {
            requireIdentity(id); requireIdentity(revision)
            require(release == null || metadata.isEmpty())
            val individual = tiles.flatMap { it.blobs }.toSet()
            require(tiles.isEmpty() || release != null && objects.toSet().containsAll(individual))
            val receipt = buildJsonObject {
                if (release == null) {
                    put("metadata", metadata)
                    put("areaVersion", 1)
                } else {
                    put("areaVersion", when {
                        tiles.isEmpty() -> 2
                        tiles.any { it.slices.isNotEmpty() } -> 5
                        else -> 4
                    })
                    if (tiles.isNotEmpty()) putJsonArray("tileSets") { tiles.forEach { add(it.json()) } }
                    put("snapshot", release.hash)
                    put("snapshotBytes", release.bytes.size)
                }
                put("packId", id); put("revision", revision)
                putJsonArray("objects") { objects.filterNot { it in individual }.sortedBy { it.sha256 }.forEach { b -> add(buildJsonObject {
                    put("sha256", b.sha256); put("bytes", b.bytes)
                }) } }
            }
            return parseArea(receipt.toString(), receipt, release)
        }
        private fun parseArea(text: String, root: JsonObject, release: AreaRelease?): HostedManifest {
            val version = root.number("areaVersion")
            require(if (release == null) version == 1L else version in 2L..5L)
            val sets = when (version) {
                4L, 5L -> TileReceipt.readAll(root.getValue("tileSets").jsonArray).also { layers ->
                    require((version == 5L) == layers.any { it.slices.isNotEmpty() })
                }
                3L -> listOf(TileReceipt.parse(root.getValue("elevation").jsonObject, legacyTerrain = true))
                else -> emptyList()
            }
            val id = root.string("packId").also(::requireIdentity)
            val revision = root.string("revision").also(::requireIdentity)
            val components = root.array("objects").map {
                val o = it.jsonObject; val hash = o.string("sha256")
                HostedComponent(hash, "pmtiles", ObjectRef("/v1/o/$hash.pmtiles", hash, o.number("bytes")))
            }
            val seen = mutableMapOf<String, Long>()
            val tiles = sets.flatMap { set ->
                set.parts.mapNotNull { (tile, blob) ->
                    if (blob == null) return@mapNotNull null
                    // Identical tiles (e.g. blank imagery) share a file across layers.
                    val prior = seen.put(blob.sha256, blob.bytes)
                    require(prior == null || prior == blob.bytes)
                    if (prior != null) null else HostedComponent(blob.sha256, set.layer.format,
                        ObjectRef(set.layer.path(set.release, tile), blob.sha256, blob.bytes, set.slices[tile]))
                }
            }
            val all = components + tiles
            require(all.map { it.id }.distinct().size == all.size)
            val inline = if (release == null) root.string("metadata") else null
            return HostedManifest(id, revision, all, text, inline, "", false, false, release, sets, isArea = true)
        }
        fun parse(bytes: ByteArray): HostedManifest = parseStored(bytes) { _, _ -> error("Missing local area release") }

        /** Only the local store can resolve a shared snapshot. A hosted file cannot request one. */
        fun parseStored(bytes: ByteArray, load: (String, Int) -> AreaRelease): HostedManifest {
            val (text, root) = metadata(bytes, 64 * 1024 * 1024)
            if (root["areaVersion"] != null) {
                val release = if (root.number("areaVersion") in 2L..5L) {
                    require("metadata" !in root)
                    val hash = root.string("snapshot").also(::requireHash)
                    val count = root.number("snapshotBytes").also { require(it in 1L..AreaRelease.MAX_BYTES.toLong()) }.toInt()
                    load(hash, count).also { require(it.hash == hash && it.bytes.size == count) }
                } else null
                return parseArea(text, root, release)
            }
            require(bytes.size <= METADATA_LIMIT)
            require(root.number("schemaVersion") == 1L) { "Unsupported hosted schema" }
            val id = root.string("packId").also(::requireIdentity)
            val revision = root.string("revision").also(::requireIdentity)
            val sourceHash = root.string("fixtureManifestSha256").also(::requireHash)
            val delivery = root.getValue("delivery").jsonObject
            require(delivery.string("mode") == "same-origin-objects" && delivery.bool("hosted"))
            val fixture = root.getValue("fixture").jsonObject
            require(fixture.number("manifestVersion") == 1L) { "Unsupported fixture schema" }
            require(fixture.string("packId") == id && fixture.string("revision") == revision)
            val sourceText = fixture.toString()
            val projection = PackManifest.parse(sourceText)
            require(ManifestValidator.validate(projection).isEmpty())
            val bbox = projection.bbox
            require(bbox.size == 4 && bbox.all { it.isFinite() })
            require(bbox[0] in -180.0..180.0 && bbox[2] in -180.0..180.0 &&
                bbox[1] in -90.0..90.0 && bbox[3] in -90.0..90.0)
            require(bbox[0] < bbox[2] && bbox[1] < bbox[3])
            projection.bounds
            val components = root.array("components").map {
                val o = it.jsonObject
                require("localPath" !in o) { "Hosted objects must use URLs" }
                val componentId = o.string("id").also(::requireIdentity)
                val format = o.string("format")
                val extension = if (format == "text") "txt" else format
                require(extension in extensions) { "Unsupported storage format" }
                val ref = reference(o)
                require(ref.url == "/objects/${ref.sha256}.$extension")
                HostedComponent(componentId, format, ref)
            }
            require(components.isNotEmpty() && components.size <= 1024)
            require(components.map { it.id }.distinct().size == components.size)
            require(components.groupBy { it.objectRef.sha256 }.values.all { list ->
                list.map { it.objectRef.bytes }.distinct().size == 1
            })
            val originals = fixture.array("components").map { it.jsonObject }
            require(originals.size == components.size)
            require(originals.map { it.string("id") }.distinct().size == originals.size)
            for (c in components) {
                val original = originals.single { it.string("id") == c.id }
                require(original.string("sha256") == c.objectRef.sha256 && original.number("bytes") == c.objectRef.bytes)
                require(original.string("format") == c.format)
                // Compare every field, not only fields known to today's typed projection.
                val hosted = root.array("components").single { it.jsonObject.string("id") == c.id }.jsonObject
                require(JsonObject(original - "localPath") == JsonObject(hosted - "url")) { "Component metadata changed" }
            }
            require(components.sumOf { it.objectRef.bytes } <= 512L * 1024 * 1024 * 1024)
            projection.totalComponentBytes?.let { require(it == components.sumOf { c -> c.objectRef.bytes }) }
            val ready = fixture.bool("integrationReady")
            val complete = fixture["dependencies"]?.jsonObject?.get("status")?.jsonPrimitive?.content == "complete"
            require(!ready || complete) { "Readiness contradicts dependencies" }
            return HostedManifest(id, revision, components, text, sourceText, sourceHash, ready, complete)
        }
    }
}

private fun reference(o: JsonObject) = ObjectRef(o.string("url"), o.string("sha256"), o.number("bytes"))
private fun metadata(bytes: ByteArray, limit: Int = METADATA_LIMIT): Pair<String, JsonObject> {
    require(bytes.size in 1..limit) { "Metadata exceeds 256 KiB" }
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    var depth = 0
    var quoted = false
    var escaped = false
    for (char in text) {
        if (quoted) {
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == '"') quoted = false
        } else when (char) {
            '"' -> quoted = true
            '{', '[' -> { depth++; require(depth <= 64) { "Metadata nesting exceeds limit" } }
            '}', ']' -> depth--
        }
    }
    return text to Json.parseToJsonElement(text).jsonObject
}
private fun JsonObject.string(key: String): String {
    val value = getValue(key).jsonPrimitive
    require(value.isString)
    return value.content
}
private fun JsonObject.number(key: String): Long {
    val value = getValue(key).jsonPrimitive
    require(!value.isString)
    return value.long
}
private fun JsonObject.bool(key: String): Boolean {
    val value = getValue(key).jsonPrimitive
    require(!value.isString)
    return value.boolean
}
private fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
