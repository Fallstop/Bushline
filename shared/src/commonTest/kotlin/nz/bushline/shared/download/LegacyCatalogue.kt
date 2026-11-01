package nz.bushline.shared.download
import kotlinx.serialization.json.*
data class ManifestRef(
    val packId: String, val revision: String, val url: String, val sha256: String, val bytes: Long,
) {
    init {
        requireIdentity(packId)
        requireIdentity(revision)
        requireHash(sha256)
        require(bytes in 1..METADATA_LIMIT.toLong())
        require(url == "/v1/packs/$packId/$revision/manifest.json")
    }
}


class HostedCatalogue private constructor(
    val packs: List<ManifestRef>, val objects: List<ObjectRef>, val originalJson: String,
) {
    fun validate(manifest: HostedManifest) {
        require(packs.any { it.packId == manifest.packId && it.revision == manifest.revision })
        require(manifest.components.all { c -> c.objectRef in objects }) { "Unlisted object" }
    }

    companion object {
        fun parse(bytes: ByteArray): HostedCatalogue {
            val (text, root) = metadata(bytes)
            require(root.number("schemaVersion") == 1L) { "Unsupported catalogue schema" }
            val packs = root.array("packs").map {
                val o = it.jsonObject
                ManifestRef(o.string("packId"), o.string("revision"), o.string("url"), o.string("sha256"), o.number("bytes"))
            }
            val objects = root.array("objects").map { reference(it.jsonObject) }
            require(packs.map { it.packId to it.revision }.distinct().size == packs.size)
            require(objects.map { it.url }.distinct().size == objects.size)
            require(objects.groupBy { it.sha256 }.values.all { list -> list.map { it.bytes }.distinct().size == 1 })
            return HostedCatalogue(packs, objects, text)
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
