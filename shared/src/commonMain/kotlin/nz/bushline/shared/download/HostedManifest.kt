package nz.bushline.shared.download

import kotlinx.serialization.json.*
import nz.bushline.shared.pack.ManifestValidator
import nz.bushline.shared.pack.PackManifest

const val METADATA_LIMIT = 256 * 1024
const val OBJECT_LIMIT = 64L * 1024 * 1024 * 1024
private val identityPattern = Regex("[a-z0-9][a-z0-9._-]{0,95}")
private val hashPattern = Regex("[0-9a-f]{64}")
private val extensions = setOf("pmtiles", "geojson", "json", "txt", "png", "webp", "pbf")

fun requireIdentity(value: String) {
    require(identityPattern.matches(value) && value != "." && value != "..") { "Unsafe identity" }
}
fun requireHash(value: String) { require(hashPattern.matches(value)) { "Invalid SHA-256" } }

data class ObjectRef(val url: String, val sha256: String, val bytes: Long) {
    init {
        requireHash(sha256)
        require(bytes in 1..OBJECT_LIMIT) { "Invalid object size" }
        require((extensions.any { url == "/objects/$sha256.$it" } || url == "/v1/o/$sha256.pmtiles")) { "Invalid object URL" }
    }
    val etag: String get() = "\"sha256-$sha256\""
}

data class HostedComponent(val id: String, val format: String, val objectRef: ObjectRef)

/** Parsing never discards provenance, coverage, dependency or future metadata fields. */
class HostedManifest private constructor(
    val packId: String,
    val revision: String,
    val components: List<HostedComponent>,
    val originalJson: String,
    val sourceManifestJson: String,
    val fixtureManifestSha256: String,
    val publisherIntegrationReady: Boolean,
    val dependenciesComplete: Boolean,
) {
    val totalUniqueBytes: Long get() = components.distinctBy { it.objectRef.sha256 }.sumOf { it.objectRef.bytes }
    // Storage validation cannot prove renderer, codec, style, glyph or sprite compatibility.
    val nativeRenderReady: Boolean get() = false

    fun fixtureProjection(): PackManifest = PackManifest.parse(sourceManifestJson)

    companion object {
        fun area(id: String, revision: String, objects: List<nz.bushline.shared.tileapi.Blob>, metadata: String = ""): HostedManifest {
            requireIdentity(id); requireIdentity(revision)
            return parse(buildJsonObject {
                put("metadata", metadata)
                put("areaVersion", 1); put("packId", id); put("revision", revision)
                putJsonArray("objects") { objects.sortedBy { it.sha256 }.forEach { b -> add(buildJsonObject {
                    put("sha256", b.sha256); put("bytes", b.bytes)
                }) } }
            }.toString().encodeToByteArray())
        }
        private fun parseArea(text: String, root: JsonObject): HostedManifest {
            require(root.number("areaVersion") == 1L)
            val id = root.string("packId").also(::requireIdentity)
            val revision = root.string("revision").also(::requireIdentity)
            val components = root.array("objects").map {
                val o = it.jsonObject; val hash = o.string("sha256")
                HostedComponent(hash, "pmtiles", ObjectRef("/v1/o/$hash.pmtiles", hash, o.number("bytes")))
            }
            require(components.map { it.id }.distinct().size == components.size)
            return HostedManifest(id, revision, components, text, root.string("metadata"), "", false, false)
        }
        fun parse(bytes: ByteArray): HostedManifest {
            val (text, root) = metadata(bytes, 64 * 1024 * 1024)
            if (root["areaVersion"] != null) return parseArea(text, root)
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
