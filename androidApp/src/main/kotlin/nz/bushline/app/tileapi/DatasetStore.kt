package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.sha256
import nz.bushline.app.download.hex
import nz.bushline.shared.tileapi.Dataset
import nz.bushline.shared.tileapi.DatasetFile
import nz.bushline.shared.tileapi.JSON_LIMIT
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.zip.GZIPInputStream
import java.security.MessageDigest

/**
 * Verified dataset files under the private tile-api root. Keep the release gzip for files always
 * read whole and use seekable blocks for random access. Earlier raw installs remain usable in place.
 * A dataset becomes installed only after every file verifies, so an interrupted
 * update leaves the previous one in place. Synchronous IO API: call off the main thread.
 */
class DatasetStore(
    private val transport: DownloadTransport,
    private val root: File,
    private val disk: DurableFiles = DurableFiles(),
    private val indexWrites: Executor = Executor(Runnable::run),
) {
    private val files get() = dir("files")
    private val installed get() = dir("installed")
    private val blocks get() = File(root, "blocks")

    /** Optional derived data. It never participates in installation or verification. */
    class Index(val file: File, val writes: Executor = Executor(Runnable::run))

    class Installed(val dataset: Dataset, val files: Map<String, File>, internal val index: Index? = null) {
        fun read(id: String): ByteArray {
            val file = files.getValue(id)
            if (file.extension != "gz") return DatasetBlocks.read(file)
            val f = requireNotNull(dataset.file(id))
            return file.inputStream().use { raw ->
                GZIPInputStream(raw, DatasetBlocks.BLOCK).use { it.exactly(f.content.bytes) }
            }
        }
    }

    private fun data(dataset: Dataset, paths: Map<String, File>) =
        Installed(dataset, paths, Index(File(root, "${dataset.id}.index"), indexWrites))

    private fun dir(name: String) = File(root, name).also { check(it.isDirectory || it.mkdirs()) }

    /** The last fully installed version of [id], with every file re-verified, or null if there is none. */
    @Synchronized fun installed(id: String): Installed? {
        val record = File(installed, "$id.json").takeIf { it.isFile } ?: return null
        val bytes = record.boundedBytes(JSON_LIMIT)
        val dataset = Dataset.parse(bytes, id, sha256(bytes))
        return data(dataset, dataset.files.associate { f ->
            f.id to requireNotNull(verified(id, f)) { "Installed dataset $id lost file ${f.id}" }
        })
    }

    /** Files an install is downloading or reading; [prune] leaves them, since no record names them yet. */
    private val busy = HashMap<String, Int>()

    /**
     * Downloads and verifies every missing file, then records [v] as the installed version only if
     * [accept] succeeds on it, so data the app cannot use never replaces the last working version.
     * Only recording takes the store's lock: one dataset's slow download or parse never holds up another's.
     */
    fun <T> install(v: VerifiedDataset, wholeFiles: Boolean = false, accept: (Installed) -> T): T {
        val names = names(v.dataset)
        synchronized(this) { names.forEach { busy[it] = (busy[it] ?: 0) + 1 } }
        try {
            val out = v.dataset.files.associate { f -> f.id to (verified(v.dataset.id, f) ?: download(v.dataset.id, f, wholeFiles)) }
            val result = accept(data(v.dataset, out))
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
            names(Dataset.parse(bytes, record.name.removeSuffix(".json"), sha256(bytes)))
        }.toSet()
        // A partial download is its target's name and "~part"; it is the install's own until that ends.
        for (dir in listOf(files, blocks)) {
            dir.listFiles().orEmpty().filter { it.name !in live && it.name.substringBefore("~") !in busy }.forEach(disk::delete)
        }
    }

    private fun target(f: DatasetFile) = File(files, "${f.content.sha256}.geojson")

    private fun blocked(f: DatasetFile) = File(blocks, "${f.content.sha256}.${DatasetBlocks.EXTENSION}")

    private fun gzip(id: String, f: DatasetFile) = File(blocks, "$id-${f.blob.sha256}.${f.content.sha256}.gz")

    private fun names(d: Dataset) = d.files.flatMap { listOf(target(it).name, blocked(it).name, gzip(d.id, it).name) }

    private fun verified(id: String, f: DatasetFile): File? =
        gzip(id, f).takeIf { it.isFile && it.length() == f.blob.bytes && sha256(it) == f.blob.sha256 }
            ?: blocked(f).takeIf { DatasetBlocks.verified(it, f.content) }
            ?: target(f).takeIf { it.isFile && it.length() == f.content.bytes && sha256(it) == f.content.sha256 }

    /** A consumer that keeps its own compact index never needs a second, permanent copy of the GeoJSON. */
    internal fun verifiedContent(f: DatasetFile): ByteArray {
        return content(f, downloadObject(f))
    }

    private fun content(f: DatasetFile, packed: ByteArray): ByteArray {
        val bytes = GZIPInputStream(packed.inputStream(), DatasetBlocks.BLOCK).use { it.exactly(f.content.bytes) }
        require(sha256(bytes) == f.content.sha256) { "Dataset file ${f.id} content mismatch" }
        return bytes
    }

    private fun downloadObject(f: DatasetFile): ByteArray {
        val packed = transport.get(f.url, emptyMap()).use { r ->
            require(r.status == 200 && r.header("Content-Encoding") == null) { "Dataset object ${f.id}: HTTP ${r.status}" }
            r.header("Content-Length")?.toLongOrNull()?.let { require(it == f.blob.bytes) }
            r.body.use { it.exactly(f.blob.bytes) }
        }
        require(sha256(packed) == f.blob.sha256) { "Dataset object ${f.id} integrity mismatch" }
        return packed
    }

    private fun checkedObject(f: DatasetFile, packed: ByteArray): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        GZIPInputStream(packed.inputStream(), DatasetBlocks.BLOCK).use { input ->
            val buffer = ByteArray(DatasetBlocks.BLOCK)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= f.content.bytes)
                hash.update(buffer, 0, n)
            }
            require(total == f.content.bytes && hex(hash.digest()) == f.content.sha256) { "Dataset content mismatch" }
        }
        return packed
    }

    private fun download(id: String, f: DatasetFile, wholeFiles: Boolean): File {
        // Named for this download alone: two installs fetching the same object never share a partial file.
        val compact = f.content.bytes > DatasetBlocks.BLOCK
        val path = when {
            !compact -> target(f)
            wholeFiles -> gzip(id, f)
            else -> blocked(f)
        }
        val dir = path.parentFile!!
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
        val temp = File.createTempFile(path.name + "~", "~part", dir)
        try {
            val packed = downloadObject(f)
            if (compact && !wholeFiles) {
                GZIPInputStream(packed.inputStream(), DatasetBlocks.BLOCK).use { DatasetBlocks.write(temp, f.content, it) }
            } else {
                // Check both hashes even when keeping the smaller original object.
                val bytes = if (compact) checkedObject(f, packed) else content(f, packed)
                FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            }
            disk.move(temp, path)
            return path
        } finally {
            if (temp.exists()) disk.delete(temp)
        }
    }
}

/** The descriptor was verified and caps both sizes. Read into the final array without growing and copying it. */
private fun InputStream.exactly(bytes: Long): ByteArray {
    require(bytes in 1..nz.bushline.shared.tileapi.DATASET_CONTENT_LIMIT)
    val out = ByteArray(bytes.toInt())
    var at = 0
    while (at < out.size) {
        val n = read(out, at, out.size - at)
        require(n > 0) { "Dataset object shorter than expected" }
        at += n
    }
    require(read() == -1) { "Dataset object exceeds its declared size" }
    return out
}
