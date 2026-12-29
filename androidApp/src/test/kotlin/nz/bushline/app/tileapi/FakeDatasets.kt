package nz.bushline.app.tileapi

import nz.bushline.app.download.sha256
import nz.bushline.app.topo.Zstd
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Stands in for the app's library, which JVM tests do not have: its frames are gzip under another name. */
object FakeZstd : Zstd {
    override val available = true
    fun frame(text: String) = FakeDatasets.gzip(text.toByteArray())
    override fun unpack(frame: ByteArray, out: ByteArray): Boolean =
        runCatching { GZIPInputStream(frame.inputStream()).use { it.readBytes() } }.getOrNull()?.takeIf { it.size == out.size }?.copyInto(out) != null
}

object FakeDatasets {
    const val DESCRIPTOR = "/v1/r/r1/datasets/doc.json"
    const val ATTRIBUTION = "DOC tracks, huts and campsites: © Crown copyright, DOC, CC BY 4.0. Taken on 2026-11-03."

    val tracks = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:T1","geometry":{"type":"LineString","coordinates":[[172.5,-41.0],[172.6,-41.1]]},"properties":{"assetId":"T1","name":"National track","characteristics":{"USER_STATUS":["OPEN"]},"quality":{},"clipped":false}}]}"""
    val huts = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H1","geometry":{"type":"Point","coordinates":[172.5,-41.0]},"properties":{"assetId":"H1","name":"National hut","characteristics":{"WEB_HUT_BUNKS":["6"]},"rawProperties":{"SubObjectType":"Standard Hut"}}}]}"""
    val campsites = huts.replace("H1", "C1").replace("National hut", "National campsite")
    val all = mapOf("tracks" to tracks, "huts" to huts, "campsites" to campsites)

    fun gzip(bytes: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes) } }.toByteArray()

    /** Adds the descriptor and objects to [paths]; returns the release pointer's dataset record. */
    fun publish(files: Map<String, String>, paths: MutableMap<String, ByteArray>, attribution: String = ATTRIBUTION): String {
        val records = files.map { (id, text) ->
            val content = text.toByteArray(); val packed = gzip(content); val sha = sha256(packed)
            paths["/v1/o/$sha.geojson.gz"] = packed
            """{"id":"$id","format":"geojson","compression":"gzip","url":"/v1/o/$sha.geojson.gz","sha256":"$sha","bytes":${packed.size},"content":{"sha256":"${sha256(content)}","bytes":${content.size}},"features":1}"""
        }
        val descriptor = """{"schemaVersion":1,"id":"doc","name":"DOC","snapshotDate":"2026-11-03","attribution":"$attribution","files":[${records.joinToString(",")}],"sources":[{"id":"doc-tracks","title":"DOC Tracks","licensors":["DOC"],"producers":[],"licence":"CC-BY-4.0","licenceUrl":"https://creativecommons.org/licenses/by/4.0/"}]}""".toByteArray()
        paths[DESCRIPTOR] = descriptor
        return """{"id":"doc","url":"$DESCRIPTOR","sha256":"${sha256(descriptor)}","bytes":${descriptor.size}}"""
    }
}
