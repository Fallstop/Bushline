package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.shared.tileapi.INDEX_LIMIT
import nz.bushline.shared.tileapi.JSON_LIMIT

/** Same envelope for the current release and offline areas. Each embedded
 * document must be recovered byte-for-byte before checking its hash. */
internal class StoredCatalogue(
    val pointer: ByteArray,
    val layers: List<Components>,
    val datasets: Map<String, ByteArray>,
) {
    class Components(val descriptor: ByteArray, val cells: ByteArray)

    companion object {
        fun read(bytes: ByteArray): StoredCatalogue = Published(bytes).read() ?: general(bytes)

        /** Also accepts releases from before datasets, changed key order and escaped Unicode. */
        private fun general(bytes: ByteArray): StoredCatalogue {
            val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            fun JsonObject.body(key: String) = getValue(key).jsonPrimitive.content.encodeToByteArray()
            val layers = root.getValue("layers").jsonArray.map {
                val o = it.jsonObject
                Components(o.body("layer"), o.body("cells"))
            }
            val datasets = root["datasets"]?.jsonArray?.associate { item ->
                item.jsonObject.let { it.getValue("id").jsonPrimitive.content to it.body("descriptor") }
            }.orEmpty()
            return StoredCatalogue(root.body("pointer"), layers, datasets)
        }
    }

    /** Unquote the strings written by MetadataClient directly into UTF-8 arrays.
     * Every inner document still goes through its original strict reader. */
    private class Published(val data: ByteArray) {
        private var at = 0

        private fun take(token: String): Boolean {
            if (data.size - at < token.length) return false
            for (i in token.indices) if (data[at+i].toInt() != token[i].code) return false
            at += token.length
            return true
        }

        private fun string(cap: Int): ByteArray? {
            if (!take("\"")) return null
            val start = at
            var escapes = 0
            while (at < data.size) {
                val byte = data[at++].toInt()
                if (byte == '"'.code) {
                    val count = at-start-escapes-1
                    if (count > cap) return null
                    if (escapes == 0) return data.copyOfRange(start,at-1)
                    val result = ByteArray(count)
                    var i = start
                    for (j in result.indices) {
                        if (data[i].toInt() == '\\'.code) i++
                        result[j] = data[i++]
                    }
                    return result
                }
                if (byte == '\\'.code) {
                    if (at == data.size) return null
                    when (data[at++].toInt()) {
                        '"'.code, '\\'.code -> escapes++
                        else -> return null
                    }
                } else if (byte in 0..31) return null
            }
            return null
        }

        fun read(): StoredCatalogue? {
            if (!take("{\"pointer\":")) return null
            val pointer = string(JSON_LIMIT) ?: return null
            if (!take(",\"layers\":[")) return null
            val layers = mutableListOf<Components>()
            if (!take("]")) {
                do {
                    if (!take("{\"layer\":")) return null
                    val layer = string(JSON_LIMIT) ?: return null
                    if (!take(",\"cells\":")) return null
                    val cells = string(INDEX_LIMIT) ?: return null
                    if (!take("}")) return null
                    layers.add(Components(layer,cells))
                } while (take(","))
                if (!take("]")) return null
            }
            if (!take(",\"datasets\":[")) return null
            val datasets = mutableMapOf<String,ByteArray>()
            if (!take("]")) {
                do {
                    if (!take("{\"id\":")) return null
                    val id = string(64)?.decodeToString(throwOnInvalidSequence = true) ?: return null
                    if (!take(",\"descriptor\":")) return null
                    val descriptor = string(JSON_LIMIT) ?: return null
                    // A dataset unknown to the release is skipped by the consumer. Check
                    // UTF-8 here as well so the outer envelope stays just as strict.
                    descriptor.decodeToString(throwOnInvalidSequence = true)
                    if (!take("}")) return null
                    datasets[id] = descriptor
                } while (take(","))
                if (!take("]")) return null
            }
            if (!take("}") || at != data.size) return null
            return StoredCatalogue(pointer, layers, datasets)
        }
    }
}
