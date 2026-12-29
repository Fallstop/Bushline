package nz.bushline.shared.tileapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Decompressed size cap per dataset file; a file is read whole to parse it. */
const val DATASET_CONTENT_LIMIT = 64L * 1024 * 1024
const val DATASET_MAX_FILES = 16

data class DatasetRef(val id: String, val json: JsonRef)

/** One gzip GeoJSON file: [blob] is the stored gzip object, [content] the decompressed bytes. */
data class DatasetFile(val id: String, val blob: Blob, val content: Blob, val features: Int) {
    val url get() = "/v1/o/${blob.sha256}.geojson.gz"

    /** [content] as one zstd frame, by its own hash as nothing states the frame's. Not every server has it. */
    val zstdUrl get() = "/v1/o/${content.sha256}.geojson.zst"
}

data class Dataset(
    val id: String,
    val name: String,
    val snapshotDate: String,
    val attribution: String,
    val files: List<DatasetFile>,
    val sourceIds: Set<String>,
    /** SHA-256 of the descriptor bytes; release-independent, so it names the data itself. */
    val revision: String,
    val original: JsonObject,
) {
    fun file(id: String): DatasetFile? = files.firstOrNull { it.id == id }

    companion object {
        /** [sha256] must be the verified hash of [bytes]. */
        fun parse(bytes: ByteArray, id: String, sha256: String): Dataset {
            identity(id); hash(sha256)
            val o = json(bytes, JSON_LIMIT)
            require(o.n("schemaVersion") == 1L && o.s("id") == id)
            val name = o.s("name").also { require(it.isNotBlank()) }
            val attribution = o.s("attribution").also { require(it.isNotBlank()) }
            val date = o.s("snapshotDate").also { require(validDate(it)) }
            val files = o.a("files").map { e ->
                val f = e.jsonObject
                require(f.s("format") == "geojson" && f.s("compression") == "gzip")
                val blob = Blob(f.s("sha256"), f.n("bytes"))
                val content = f.getValue("content").jsonObject.let { Blob(it.s("sha256"), it.n("bytes")) }
                require(blob.bytes <= DATASET_CONTENT_LIMIT && content.bytes <= DATASET_CONTENT_LIMIT)
                val count = f.n("features").also { require(it in 0..Int.MAX_VALUE) }.toInt()
                DatasetFile(identity(f.s("id")), blob, content, count).also { require(f.s("url") == it.url) }
            }
            require(files.size in 1..DATASET_MAX_FILES && files.map { it.id }.distinct().size == files.size)
            val sources = sources(o.a("sources")).also { require(it.isNotEmpty()) }
            return Dataset(id, name, date, attribution, files, sources, sha256, o)
        }
    }
}
