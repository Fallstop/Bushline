package nz.bushline.app.download

import nz.bushline.shared.download.HostedManifest
import nz.bushline.shared.download.ObjectRef
import java.io.ByteArrayInputStream
import java.io.InputStream

internal fun hosted(data: ByteArray, id: String = "test-pack", revision: String = "r1"): HostedManifest {
    val hash = sha256(data)
    val common = """"id":"vector","format":"pmtiles","sha256":"$hash","bytes":${data.size},"coverage":{"note":"partial"}"""
    return HostedManifest.parse("""
        {"schemaVersion":1,"packId":"$id","revision":"$revision","fixtureManifestSha256":"${"a".repeat(64)}",
         "fixture":{"manifestVersion":1,"packId":"$id","revision":"$revision","coverageLabel":"Partial",
          "bbox":[173,-41,174,-40],"integrationReady":false,"dependencies":{"status":"missing"},
          "sources":[],"unknownProvenance":{"retained":true},
          "components":[{$common,"localPath":"historical/path.pmtiles"}]},
         "components":[{$common,"url":"/objects/$hash.pmtiles"}],
         "delivery":{"mode":"same-origin-objects","hosted":true}}
    """.trimIndent().toByteArray())
}

internal class Response(
    override val status: Int,
    private val headers: Map<String, String>,
    override val body: InputStream = ByteArrayInputStream(byteArrayOf()),
) : HttpResponse {
    override fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
    override fun close() { body.close() }
}

internal fun response(
    ref: ObjectRef, data: ByteArray, start: Int = 0, status: Int = if (start == 0) 200 else 206,
    headers: Map<String, String> = emptyMap(),
): Response {
    val defaults = mutableMapOf("ETag" to ref.etag, "Content-Length" to (ref.bytes - start).toString())
    if (status == 206) defaults["Content-Range"] = "bytes $start-${ref.bytes - 1}/${ref.bytes}"
    defaults.putAll(headers)
    return Response(status, defaults, ByteArrayInputStream(data.copyOfRange(start, data.size)))
}

internal class MemoryTransport(private val data: ByteArray) : DownloadTransport {
    val requests = mutableListOf<Map<String, String>>()
    val ref = hosted(data).components.single().objectRef
    override fun get(path: String, headers: Map<String, String>): HttpResponse {
        requests += headers
        val start = headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        return if (start == data.size) Response(416, mapOf("Content-Length" to "0", "Content-Range" to "bytes */${data.size}"))
        else response(ref, data, start)
    }
}
