package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.sha256
import nz.bushline.shared.tileapi.Dataset
import nz.bushline.shared.tileapi.DatasetFile
import nz.bushline.shared.tileapi.JSON_LIMIT
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Verified dataset files under the private tile-api root, kept decompressed so MapLibre can read
 * them from disk. A dataset becomes installed only after every file verifies, so an interrupted
 * update leaves the previous one in place. Synchronous IO API: call off the main thread.
 */
class DatasetStore(private val transport: DownloadTransport, private val root: File, private val disk: DurableFiles = DurableFiles()) {
    private val files get() = dir("files")
    private val installed get() = dir("installed")

    class Installed(val dataset: Dataset, val files: Map<String, File>)

    private fun dir(name: String) = File(root, name).also { check(it.isDirectory || it.mkdirs()) }

    /** The last fully installed version of [id], with every file re-verified, or null if there is none. */
    @Synchronized fun installed(id: String): Installed? {
        val record = File(installed, "$id.json").takeIf { it.isFile } ?: return null
        val bytes = record.boundedBytes(JSON_LIMIT)
        val dataset = Dataset.parse(bytes, id, sha256(bytes))
        return Installed(dataset, dataset.files.associate { f ->
            f.id to requireNotNull(verified(f)) { "Installed dataset $id lost file ${f.id}" }
        })
    }

    /** Files an install is downloading or reading; [prune] leaves them, since no record names them yet. */
    private val busy = HashMap<String, Int>()

    /**
     * Downloads and verifies every missing file, then records [v] as the installed version only if
     * [accept] succeeds on it, so data the app cannot use never replaces the last working version.
     * Only recording takes the store's lock: one dataset's slow download or parse never holds up another's.
     */
    fun <T> install(v: VerifiedDataset, accept: (Installed) -> T): T {
        val names = v.dataset.files.map { target(it).name }
        synchronized(this) { names.forEach { busy[it] = (busy[it] ?: 0) + 1 } }
        try {
            val out = v.dataset.files.associate { f -> f.id to (verified(f) ?: download(f)) }
            val result = accept(Installed(v.dataset, out))
            synchronized(this) { disk.write(File(installed, "${v.dataset.id}.json"), v.descriptor) }
            return result
        } finally {
            synchronized(this) { names.forEach { n -> val left = busy.getValue(n) - 1; if (left > 0) busy[n] = left else busy.remove(n) } }
        }
    }

    fun install(v: VerifiedDataset): Installed = install(v) { it }

    /** Removes files no installed dataset uses. Call only before any file is handed to a reader. */
    @Synchronized fun prune() {
        val live = installed.listFiles().orEmpty().filter { it.name.endsWith(".json") }.flatMap { record ->
            val bytes = record.boundedBytes(JSON_LIMIT)
            Dataset.parse(bytes, record.name.removeSuffix(".json"), sha256(bytes)).files.map { target(it).name }
        }.toSet()
        // A partial download is its target's name and "~part"; it is the install's own until that ends.
        files.listFiles().orEmpty().filter { it.name !in live && it.name.substringBefore("~") !in busy }.forEach(disk::delete)
    }

    private fun target(f: DatasetFile) = File(files, "${f.content.sha256}.geojson")

    private fun verified(f: DatasetFile): File? =
        target(f).takeIf { it.isFile && it.length() == f.content.bytes && sha256(it) == f.content.sha256 }

    private fun download(f: DatasetFile): File {
        val packed = transport.get(f.url, emptyMap()).use { r ->
            require(r.status == 200 && r.header("Content-Encoding") == null) { "Dataset object ${f.id}: HTTP ${r.status}" }
            r.header("Content-Length")?.toLongOrNull()?.let { require(it == f.blob.bytes) }
            r.body.use { it.bounded(f.blob.bytes) }
        }
        require(packed.size.toLong() == f.blob.bytes && sha256(packed) == f.blob.sha256) { "Dataset object ${f.id} integrity mismatch" }
        // Named for this download alone: two installs fetching the same object never share a partial file.
        val temp = File.createTempFile(target(f).name + "~", "~part", files)
        GZIPInputStream(packed.inputStream()).use { input ->
            FileOutputStream(temp).use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer); if (n < 0) break
                    total += n; require(total <= f.content.bytes) { "Dataset file ${f.id} expands past its declared size" }
                    out.write(buffer, 0, n)
                }
                out.fd.sync()
            }
        }
        if (temp.length() != f.content.bytes || sha256(temp) != f.content.sha256) {
            disk.delete(temp)
            throw IllegalArgumentException("Dataset file ${f.id} content mismatch")
        }
        disk.move(temp, target(f))
        return target(f)
    }

    private fun InputStream.bounded(limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = read(buffer); if (n < 0) break
            require(out.size().toLong() + n <= limit) { "Dataset object exceeds its declared size" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
