package nz.bushline.app.tileapi

import nz.bushline.app.download.DownloadTransport
import nz.bushline.app.download.DurableFiles
import nz.bushline.app.download.HttpResponse
import nz.bushline.app.download.boundedBytes
import nz.bushline.app.download.sha256
import nz.bushline.app.topo.Zstd
import nz.bushline.app.topo.ZstdNative
import nz.bushline.shared.tileapi.DATASET_CONTENT_LIMIT
import nz.bushline.shared.tileapi.Dataset
import nz.bushline.shared.tileapi.DatasetFile
import nz.bushline.shared.tileapi.JSON_LIMIT
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.zip.GZIPInputStream

/**
 * Verified dataset files under the private tile-api root. Keep what was downloaded for files always
 * read whole and use seekable blocks for random access. That is a zstd frame, or the release's gzip where
 * the server has no frame or this build cannot unpack one. Earlier installs remain usable in place.
 * A dataset becomes installed only after every file verifies, so an interrupted
 * update leaves the previous one in place. Synchronous IO API: call off the main thread.
 */
class DatasetStore(
    private val transport: DownloadTransport,
    private val root: File,
    private val disk: DurableFiles = DurableFiles(),
    private val indexWrites: Executor = Executor(Runnable::run),
    private val zstd: Zstd = ZstdNative,
) {
    private val files get() = dir("files")
    private val installed get() = dir("installed")
    private val blocks get() = File(root, "blocks")

    /** Optional derived data. It never participates in installation or verification. */
    class Index(val file: File, val writes: Executor = Executor(Runnable::run))

    class Installed internal constructor(
        val dataset: Dataset, val files: Map<String, File>, internal val index: Index?, private val zstd: Zstd,
    ) {
        fun read(id: String): ByteArray {
            val file = files.getValue(id)
            val f = requireNotNull(dataset.file(id))
            return when (file.extension) {
                FRAME -> zstd.unpack(f, file.readBytes())
                "gz" -> file.inputStream().use { raw -> GZIPInputStream(raw, DatasetBlocks.BLOCK).use { it.exactly(f.content.bytes) } }
                else -> DatasetBlocks.read(file)
            }
        }
    }

    private fun data(dataset: Dataset, paths: Map<String, File>) =
        Installed(dataset, paths, Index(File(root, "${dataset.id}.index"), indexWrites), zstd)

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
            val out = v.dataset.files.associate { f -> f.id to (verified(v.dataset.id, f)?.takeIf(::readable) ?: download(v.dataset.id, f, wholeFiles)) }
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
            dir.listFiles().orEmpty().filter { known(it.name) !in live && known(it.name.substringBefore("~")) !in busy }.forEach(disk::delete)
        }
    }

    private fun target(f: DatasetFile) = File(files, "${f.content.sha256}.geojson")

    private fun blocked(f: DatasetFile) = File(blocks, "${f.content.sha256}.${DatasetBlocks.EXTENSION}")

    private fun gzip(id: String, f: DatasetFile) = File(blocks, "$id-${f.blob.sha256}.${f.content.sha256}.gz")

    /** A frame has the hash of its own bytes at the end of its name, as no descriptor has it. */
    private fun frame(id: String, f: DatasetFile, sha256: String) = File(blocks, "${frames(id, f)}.$sha256.$FRAME")

    private fun frames(id: String, f: DatasetFile) = "$id-${f.content.sha256}"

    /** What [names] calls a file: a frame goes by its name without that hash. */
    private fun known(name: String) = if (name.endsWith(".$FRAME")) name.dropLast(FRAME.length + 1).substringBeforeLast('.') else name

    private fun names(d: Dataset) = d.files.flatMap { listOf(target(it).name, blocked(it).name, gzip(d.id, it).name, frames(d.id, it)) }

    private fun verified(id: String, f: DatasetFile): File? =
        gzip(id, f).takeIf { it.isFile && it.length() == f.blob.bytes && sha256(it) == f.blob.sha256 }
            ?: blocked(f).takeIf { DatasetBlocks.verified(it, f.content) }
            ?: target(f).takeIf { it.isFile && it.length() == f.content.bytes && sha256(it) == f.content.sha256 }
            ?: blocks.listFiles().orEmpty().firstOrNull { it.extension == FRAME && known(it.name) == frames(id, f) && it == frame(id, f, sha256(it)) }

    /** Whether this build can read it. [installed] does not ask, as that would have every start wait for the library. */
    private fun readable(file: File) = file.extension != FRAME || zstd.available

    /** A consumer that keeps its own compact index never needs a second, permanent copy of the GeoJSON. */
    internal fun verifiedContent(f: DatasetFile): ByteArray = content(f, fetch(f))

    /** A file as it came: a zstd [frame], or the release's gzip. */
    private class Packed(val bytes: ByteArray, val frame: Boolean)

    /** Only a server's word that it has no frame is a reason to ask again, for the gzip. */
    private fun fetch(f: DatasetFile): Packed {
        if (zstd.available) transport.get(f.zstdUrl, emptyMap()).use { r ->
            if (r.status != 404) return Packed(r.whole(f) { it.atMost(f.content.bytes + FRAME_OVERHEAD) }, frame = true)
        }
        val packed = transport.get(f.url, emptyMap()).use { r ->
            r.whole(f) { body ->
                r.header("Content-Length")?.toLongOrNull()?.let { require(it == f.blob.bytes) }
                body.exactly(f.blob.bytes)
            }
        }
        require(sha256(packed) == f.blob.sha256) { "Dataset object ${f.id} integrity mismatch" }
        return Packed(packed, frame = false)
    }

    private inline fun HttpResponse.whole(f: DatasetFile, read: (InputStream) -> ByteArray): ByteArray {
        require(status == 200 && header("Content-Encoding") == null) { "Dataset object ${f.id}: HTTP $status" }
        return body.use(read)
    }

    /** Of the length that the descriptor states. Whoever takes it checks its hash. */
    private fun unpacked(f: DatasetFile, packed: Packed): ByteArray =
        if (packed.frame) zstd.unpack(f, packed.bytes)
        else GZIPInputStream(packed.bytes.inputStream(), DatasetBlocks.BLOCK).use { it.exactly(f.content.bytes) }

    private fun content(f: DatasetFile, packed: Packed): ByteArray = unpacked(f, packed).also {
        require(sha256(it) == f.content.sha256) { "Dataset file ${f.id} content mismatch" }
    }

    private fun download(id: String, f: DatasetFile, wholeFiles: Boolean): File {
        val packed = fetch(f)
        val compact = f.content.bytes > DatasetBlocks.BLOCK
        val path = when {
            !compact -> target(f)
            !wholeFiles -> blocked(f)
            packed.frame -> frame(id, f, sha256(packed.bytes))
            else -> gzip(id, f)
        }
        val dir = path.parentFile!!
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
        // Named for this download alone: two installs fetching the same object never share a partial file.
        val temp = File.createTempFile(path.name + "~", "~part", dir)
        try {
            if (compact && !wholeFiles) {
                DatasetBlocks.write(temp, f.content, unpacked(f, packed).inputStream())
            } else {
                // Check what is in it even when keeping it packed.
                val content = content(f, packed)
                FileOutputStream(temp).use { it.write(if (compact) packed.bytes else content); it.fd.sync() }
            }
            disk.move(temp, path)
            return path
        } finally {
            if (temp.exists()) disk.delete(temp)
        }
    }

    private companion object {
        /** The extension of a kept zstd frame. */
        const val FRAME = "zst"

        /** By how much a frame can be longer than what is in it, when that is short or does not pack at all. */
        const val FRAME_OVERHEAD = 4096
    }
}

private fun Zstd.unpack(f: DatasetFile, frame: ByteArray): ByteArray {
    require(f.content.bytes in 1..DATASET_CONTENT_LIMIT)
    require(available) { "Dataset file ${f.id} needs a library that this build lacks" }
    return ByteArray(f.content.bytes.toInt()).also { require(unpack(frame, it)) { "Dataset file ${f.id} does not unpack to its declared size" } }
}

/** A body whose length nothing vouches for. */
private fun InputStream.atMost(bytes: Long): ByteArray =
    readNBytes(bytes.toInt() + 1).also { require(it.size <= bytes) { "Dataset object exceeds its content" } }

/** The descriptor was verified and caps both sizes. Read into the final array without growing and copying it. */
private fun InputStream.exactly(bytes: Long): ByteArray {
    require(bytes in 1..DATASET_CONTENT_LIMIT)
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
