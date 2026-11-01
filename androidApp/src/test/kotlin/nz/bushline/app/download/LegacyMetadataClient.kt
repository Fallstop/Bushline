package nz.bushline.app.download
import nz.bushline.shared.download.*
/** Synchronous IO API: invoke on an IO executor, never the main thread. */
class HostedMetadataClient(private val transport: DownloadTransport) {
    fun catalogue(): HostedCatalogue = HostedCatalogue.parse(fetch("/v1/catalogue"))
    fun manifest(catalogue: HostedCatalogue, ref: ManifestRef): HostedManifest {
        require(ref in catalogue.packs)
        val bytes = fetch(ref.url)
        require(bytes.size.toLong() == ref.bytes && sha256(bytes) == ref.sha256) { "Manifest integrity mismatch" }
        return HostedManifest.parse(bytes).also {
            require(it.packId == ref.packId && it.revision == ref.revision)
            catalogue.validate(it)
        }
    }

    private fun fetch(path: String): ByteArray = transport.get(path, emptyMap()).use { response ->
        require(response.status == 200) { "Metadata HTTP ${response.status}" }
        require(response.header("Content-Encoding") == null) { "Encoded metadata" }
        val length = response.header("Content-Length")?.toLongOrNull()
        require(length != null && length in 1..METADATA_LIMIT.toLong())
        val bytes = response.body.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= length) { "Metadata exceeds declared length" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        require(bytes.size.toLong() == length) { "Truncated metadata" }
        bytes
    }
}
