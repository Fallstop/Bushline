package nz.bushline.app.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import nz.bushline.shared.download.*
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

data class StoredPack(
    val manifest: HostedManifest, val files: Map<String, File>, val tiles: Map<String, TilePart> = emptyMap(),
) {
    val dataStored: Boolean get() = files.size + tiles.size == manifest.components.size
    val nativeRenderReady: Boolean get() = false
}
data class StoredJob(val manifest: HostedManifest, val state: DownloadState)
data class StorageUsage(
    val logicalInstalledBytes: Long,
    val uniqueObjectBytes: Long,
    val partialBytes: Long,
    val retainedOldBytes: Long,
    val reclaimableObjectBytes: Long,
    val metadataBytes: Long,
    val usableBytes: Long,
    val safetyReserveBytes: Long,
)

/** One owner per private directory, across threads AND processes. All synchronous methods do IO. */
class DownloadStore(
    root: File,
    transport: DownloadTransport,
    private val safetyReserveBytes: Long = 16L * 1024 * 1024,
    private val usableSpace: (File) -> Long = { it.usableSpace },
    private val disk: DurableFiles = DurableFiles(),
) : Closeable {
    private val root = root.canonicalFile.apply { mkdirs() }
    private val owner = RandomAccessFile(File(this.root, "owner.lock"), "rw")
    private val ownership = try { owner.channel.tryLock() ?: error("Store already owned") }
        catch (failure: Exception) { owner.close(); throw failure }
    private val objects = directory("objects")
    private val staging = directory("staging")
    private val manifests = directory("manifests")
    private val snapshots = AreaSnapshots(directory("releases"), disk, ::requireSpace)
    private val revisions = directory("revisions")
    private val active = directory("active")
    private val jobs = directory("jobs")
    private val leases = mutableMapOf<String, Int>()
    /**
     * Objects whose hash matched, with the length and mtime they had then, kept across launches in
     * [verified]. Hashing every installed object at each start held every tile back for as long as the
     * user's offline areas took to read. An object is hashed again only when its length or mtime has
     * changed, so damage that changes neither is no longer caught at start-up.
     */
    private val hashed = mutableMapOf<String, Pair<Long, Long>>()
    // Only map receipts can be read through holes. Keep every reference for GC
    // and never hand a failed component to the renderer.
    private val unavailable = mutableSetOf<String>()
    @Synchronized fun missingObjects(): Set<String> = unavailable.toSet()
    private val verified = File(this.root, "verified")
    private var unsaved = false
    private val parsed = mutableMapOf<String, HostedManifest>()
    private var closed = false
    private var installing = false
    private val pages = TilePages(objects, disk)
    private val transfer = ObjectTransfer(staging, objects, transport, disk, pages.takeIf { disk.packBatches }, ::requireSpace)

    init {
        try {
            require(safetyReserveBytes >= 0)
            disk.syncDirectory(this.root)
            readVerified()
            pages.restore()
            recover()
        } catch (failure: Exception) {
            ownership.release()
            owner.close()
            throw failure
        }
    }

    private fun directory(name: String): File = try {
        File(root, name).apply { check(isDirectory || mkdir()) }
    } catch (failure: Exception) {
        ownership.release()
        owner.close()
        throw failure
    }
    private fun open() { check(!closed) { "Store closed" } }
    private fun requireSpace(bytes: Long) {
        require(bytes >= 0 && usableSpace(root) - safetyReserveBytes >= bytes) { "Insufficient storage" }
    }

    /** Cancellation pauses the durable job; explicit control.cancel records CANCELLED. */
    suspend fun install(
        manifest: HostedManifest,
        control: DownloadControl = DownloadControl(),
        progress: (TransferProgress) -> Unit = {},
    ): StoredPack = withContext(Dispatchers.IO) {
        val context = coroutineContext
        installBlocking(manifest, { context.ensureActive(); control.check() }, progress = progress)
    }

    @Synchronized
    fun installBlocking(
        manifest: HostedManifest,
        check: () -> Unit = {},
        /** The order objects are fetched in, by hash; the manifest's own order otherwise. Nothing else depends on it. */
        order: Comparator<String>? = null,
        progress: (TransferProgress) -> Unit = {},
    ): StoredPack {
        open()
        check(!installing) { "Reentrant install" }
        installing = true
        return try { performInstall(manifest, check, progress, order) } finally { installing = false }
    }

    private fun performInstall(
        manifest: HostedManifest, check: () -> Unit, progress: (TransferProgress) -> Unit, order: Comparator<String>?,
    ): StoredPack {
        val id = manifest.packId
        val hash = remember(manifest)
        val existingJob = readJob(id)
        require(existingJob == null || existingJob.manifest.revision == manifest.revision) { "Discard previous pending revision first" }
        job(id, hash, DownloadState.RUNNING)
        try {
            val objectsInPlan = manifest.components.map { it.objectRef }.distinctBy { it.sha256 }
            val remaining = objectsInPlan.sumOf { ref ->
                if (ref.sha256 !in unavailable && (pages.contains(ref) || File(objects, ref.sha256).isFile)) 0L else {
                    val partial = transfer.readState(ref.sha256)
                    require(partial == null || partial.ref.bytes == ref.bytes) { "Partial identity changed" }
                    ref.bytes - (partial?.offset ?: 0)
                }
            }
            requireSpace(remaining)
            val ordered = if (order == null) objectsInPlan else objectsInPlan.sortedWith(compareBy(order) { it.sha256 })
            // An explicit repair uses the ordinary durable transfer path.
            // Do not touch files when just recording a paused job.
            for (ref in ordered) if (ref.sha256 in unavailable) {
                check()
                pages.reject(ref.sha256)
                val file = File(objects, ref.sha256)
                if (file.isFile && (file.length() != ref.bytes || sha256(file, check) != ref.sha256)) disk.delete(file)
            }
            val stamps = mutableMapOf<File,Pair<Long,Long>>()
            transfer.fetchAll(ordered.filterNot { ref ->
                if (!pages.contains(ref)) false
                else {
                    check()
                    val part = pages[ref.sha256]!!
                    val stamp = stamps.getOrPut(part.file) { pages.stamp(part.file, false) }
                    if (part.present(stamp.first) && verifiedPart(part, stamp, ref.sha256, check, null)) true
                    else { pages.reject(ref.sha256); false }
                }
            }, check, progress)
            check()
            val pack = materialize(manifest, check)
            check()
            publish(id, hash)
            return pack
        } catch (failure: Exception) {
            val state = (failure as? DownloadStopped)?.state
                ?: if (failure is java.util.concurrent.CancellationException) DownloadState.PAUSED else DownloadState.FAILED
            job(id, hash, state)
            throw failure
        }
    }

    /** Reuse the same verified objects for another area, including when
     * Android cannot schedule network work. Never fall back to HTTP here. */
    @Synchronized internal fun finishLocalArea(id: String, check: () -> Unit) {
        open()
        check(!installing)
        val manifest = requireNotNull(readJob(id)).manifest
        require(manifest.isArea)
        installing = true
        try {
            check()
            materialize(manifest, check)
            check()
            publish(id, sha256(manifest.originalJson.toByteArray()))
        } finally {
            installing = false
        }
    }

    private fun publish(id: String, hash: String) {
        // Publishing the pointer is the only transition that makes a revision visible.
        disk.write(File(active, id), hash.toByteArray())
        disk.delete(File(jobs, id))
    }

    private fun remember(manifest: HostedManifest): String {
        val bytes = manifest.originalJson.toByteArray()
        require(bytes.size <= 64 * 1024 * 1024)
        val hash = sha256(bytes)
        val dir = File(revisions, manifest.packId)
        if (!dir.exists()) { check(dir.mkdir()); disk.syncDirectory(revisions) }
        val revision = File(dir, manifest.revision)
        if (revision.exists()) require(revision.boundedBytes(64).decodeToString() == hash) { "Immutable revision changed" }
        manifest.areaRelease?.let(snapshots::keep)
        val canonical = File(manifests, "$hash.json")
        if (!canonical.exists()) {
            requireSpace(bytes.size.toLong() * 2 + 4096)
            disk.write(canonical, bytes)
        }
        disk.write(revision, hash.toByteArray())
        return hash
    }

    /**
     * Read, hashed and parsed once per process: a manifest is megabytes (an area's carries its release) and
     * opening the store asked for each one four times, which held every tile request back at launch.
     */
    private fun manifest(hash: String): HostedManifest {
        requireHash(hash)
        return parsed.getOrPut(hash) {
            val bytes = File(manifests, "$hash.json").boundedBytes(64 * 1024 * 1024)
            require(sha256(bytes) == hash) { "Stored manifest corrupted" }
            HostedManifest.parseStored(bytes, snapshots::read)
        }
    }
    private fun job(id: String, hash: String, state: DownloadState) =
        disk.write(File(jobs, id), "$hash\n${state.name}".toByteArray())

    private fun readJob(id: String): StoredJob? {
        val file = File(jobs, id)
        if (!file.exists()) return null
        val fields = file.boundedBytes(128).decodeToString().split('\n')
        require(fields.size == 2)
        val m = manifest(fields[0])
        require(m.packId == id)
        return StoredJob(m, DownloadState.valueOf(fields[1]))
    }

    /** Durable bytes per unique object hash: verified objects count in full, partials at their journalled offset. */
    @Synchronized fun durableBytes(manifest: HostedManifest): Map<String, Long> {
        open()
        return manifest.components.map { it.objectRef }.distinctBy { it.sha256 }.associate { ref ->
            ref.sha256 to if (ref.sha256 !in unavailable && (pages.contains(ref) || File(objects, ref.sha256).isFile)) ref.bytes
            else transfer.readState(ref.sha256)?.takeIf { it.ref.bytes == ref.bytes }?.offset ?: 0L
        }
    }

    /**
     * Where a partly fetched object's bytes are kept. Read-only use while a transfer runs: the store's monitor is
     * held then, so this is not synchronized, and only bytes [durableBytes] reports are to be trusted.
     */
    fun partialFile(sha256: String): File = File(staging, "$sha256.part")

    @Synchronized fun jobs(): List<StoredJob> { open(); return jobs.listFiles().orEmpty().map { readJob(it.name)!! } }
    @Synchronized fun installedIds(): List<String> { open(); return active.listFiles().orEmpty().map { it.name }.sorted() }

    /** The active revision's canonical metadata, without hashing objects as [acquire] does. */
    @Synchronized fun installedManifest(packId: String): HostedManifest? { open(); return current(packId) }

    private fun current(id: String): HostedManifest? {
        requireIdentity(id)
        val file = File(active, id)
        if (!file.exists()) return null
        return manifest(file.boundedBytes(64).decodeToString()).also { require(it.packId == id) }
    }
    /** A deliberate check also catches corruption that did not change size or mtime. */
    @Synchronized fun verifyArea(id: String, check: () -> Unit = {}, progress: (Long) -> Unit = {}) {
        open()
        val receipt = requireNotNull(current(id))
        require(receipt.isArea)
        materialize(receipt, check, partialMap = true, verify = progress)
    }

    private fun materialize(manifest: HostedManifest, check: () -> Unit = {}, partialMap: Boolean = false,
                            verify: ((Long) -> Unit)? = null): StoredPack {
        val packed = mutableMapOf<String, TilePart>()
        // Stat each shared file once in this pass. Never carry this snapshot
        // across a transfer, a repair or a separate read of a receipt.
        val stamps = mutableMapOf<File,Pair<Long,Long>>()
        val files = buildMap {
            for (component in manifest.components) {
                val ref = component.objectRef
                val part = if (pages.contains(ref)) pages[ref.sha256] else null
                val file = part?.file ?: File(objects, ref.sha256)
                val stamp = part?.let { stamps.getOrPut(file) { pages.stamp(file, verify != null) } }
                val present = if (part != null) part.present(stamp!!.first) else file.isFile && file.length() == ref.bytes
                if (!present) verify?.invoke(ref.bytes)
                val valid = present && if (part != null) verifiedPart(part, stamp!!, ref.sha256, check, verify)
                    else verifiedOnce(file, ref.sha256, check, verify)
                if (valid) {
                    unavailable.remove(ref.sha256)
                    if (part == null) put(component.id, file) else packed[component.id] = part
                } else {
                    if (manifest.isArea) {
                        hashed.remove(ref.sha256)
                        unavailable.add(ref.sha256)
                    }
                    require(partialMap && manifest.isArea) { "Missing/corrupt installed object" }
                }
            }
        }
        saveVerified()
        return StoredPack(manifest, files, packed)
    }

    private fun verifiedPart(part: TilePart, stamp: Pair<Long,Long>, sha: String, check: () -> Unit, verify: ((Long) -> Unit)?): Boolean {
        if (verify == null && hashed[sha] == stamp) return true
        check()
        unsaved = true
        val ok = sha256(part.read()) == sha
        if (ok) hashed[sha] = stamp else hashed.remove(sha)
        verify?.invoke(part.size.toLong())
        return ok
    }

    private fun verifiedOnce(file: File, sha: String, check: () -> Unit, verify: ((Long) -> Unit)?): Boolean {
        val stamp = file.length() to file.lastModified()
        if (verify == null && hashed[sha] == stamp) return true
        unsaved = true
        return (sha256(file, check, verify) == sha).also { if (it) hashed[sha] = stamp else hashed.remove(sha) }
    }

    /** An unreadable record only costs one more round of hashing. */
    private fun readVerified() {
        runCatching {
            if (verified.isFile) verified.boundedBytes(4 * 1024 * 1024).decodeToString().lineSequence().forEach { line ->
                val (sha, length, time) = line.split(' ').takeIf { it.size == 3 } ?: return@forEach
                requireHash(sha)
                hashed[sha] = length.toLong() to time.toLong()
            }
        }.onFailure { hashed.clear() }
    }

    private fun saveVerified() {
        if (!unsaved) return
        hashed.keys.retainAll { pages[it] != null || File(objects, it).isFile }
        disk.write(verified, hashed.entries.joinToString("\n") { (sha, stamp) -> "$sha ${stamp.first} ${stamp.second}" }.toByteArray())
        unsaved = false
    }

    fun acquire(packId: String): PackLease? = lease(packId, partialMap = false)

    /** Renderer only. Ordinary callers and every install still require complete data. */
    internal fun acquireMap(packId: String): PackLease? = lease(packId, partialMap = true)

    @Synchronized private fun lease(packId: String, partialMap: Boolean): PackLease? {
        open()
        val manifest = current(packId) ?: return null
        val pack = materialize(manifest, partialMap = partialMap)
        val hashes = manifest.components.map { it.objectRef.sha256 }.toSet()
        hashes.forEach { leases[it] = (leases[it] ?: 0) + 1 }
        return PackLease(pack) {
            synchronized(this) {
                hashes.forEach { hash ->
                    val count = leases.getValue(hash) - 1
                    if (count == 0) leases.remove(hash) else leases[hash] = count
                }
            }
        }
    }

    @Synchronized fun deletePack(packId: String) {
        open(); check(!installing); requireIdentity(packId)
        disk.delete(File(active, packId))
        disk.delete(File(jobs, packId))
        collectGarbage()
    }
    @Synchronized fun discardJob(packId: String) {
        open(); check(!installing); requireIdentity(packId)
        disk.delete(File(jobs, packId))
        collectGarbage()
    }

    private fun installed() = active.listFiles().orEmpty().map { current(it.name)!! }
    /** The manifest hashes that installed revisions and pending jobs point at. */
    private fun pointers(): Set<String> = (active.listFiles().orEmpty().map { it.boundedBytes(64).decodeToString() } +
        jobs.listFiles().orEmpty().map { it.boundedBytes(128).decodeToString().substringBefore('\n') }).toSet()
    private fun pending() = jobs.listFiles().orEmpty().map { readJob(it.name)!!.manifest }
    private fun hashes(manifests: List<HostedManifest>) = manifests.flatMap { it.components }.map { it.objectRef.sha256 }.toSet()

    @Synchronized fun collectGarbage() {
        open(); check(!installing)
        val live = installed() + pending()
        val retained = hashes(live) + leases.keys
        // Revision files keep the immutable hash. Only live pointers need the full receipt and envelope.
        val receipts = pointers()
        parsed.keys.retainAll(receipts)
        manifests.listFiles().orEmpty().filter { it.extension == "json" && it.nameWithoutExtension !in receipts }.forEach(disk::delete)
        snapshots.retain(live.mapNotNull { it.areaRelease?.hash }.toSet())
        unavailable.retainAll(retained)
        pages.collect(retained)
        objects.listFiles().orEmpty().filter { !pages.isPage(it) && it.name !in retained }.forEach { disk.delete(it) }
        staging.listFiles().orEmpty().filter { it.name.substringBefore('.') !in retained }.forEach { disk.delete(it) }
    }

    @Synchronized fun usage(): StorageUsage {
        open()
        val installed = installed()
        val pending = pending()
        val referenced = hashes(installed + pending) + leases.keys
        val replacing = pending.map { it.packId }.toSet()
        val current = hashes(installed)
        val old = hashes(installed.filter { it.packId in replacing }) - hashes(pending)
        val objectFiles = objects.listFiles().orEmpty()
        return StorageUsage(
            installed.sumOf { m -> m.components.sumOf { it.objectRef.bytes } },
            objectFiles.sumOf { it.length() },
            staging.listFiles().orEmpty().filter { it.name.endsWith(".part") }.sumOf { it.length() },
            objectFiles.filter { it.name in old || it.name in leases.keys && it.name !in current }.sumOf { it.length() } +
                pages.bytesWhere { it in old || it in leases.keys && it !in current },
            objectFiles.filter { !pages.isPage(it) && it.name !in referenced }.sumOf { it.length() } +
                pages.bytesWhere { it !in referenced },
            root.walkTopDown().filter { it.isFile && it.parentFile != objects && !it.name.endsWith(".part") }.sumOf { it.length() },
            usableSpace(root), safetyReserveBytes,
        )
    }

    private fun recover() {
        root.walkTopDown().filter { it.isFile && it.name.endsWith("~tmp") }.toList().forEach { disk.delete(it) }
        // Fail closed on damaged referenced state; never GC from an incomplete reference graph.
        // An independently verified map tile may be absent. Receipts, their
        // snapshot and non-map manifests are still required to be intact.
        installed().forEach { materialize(it, partialMap = it.isArea) }
        jobs.listFiles().orEmpty().forEach {
            val job = readJob(it.name)!!
            val hash = sha256(job.manifest.originalJson.toByteArray())
            val pointer = File(active, it.name)
            if (pointer.exists() && pointer.boundedBytes(64).decodeToString() == hash &&
                job.manifest.components.none { it.objectRef.sha256 in unavailable }) disk.delete(it)
            else if (job.state == DownloadState.RUNNING) job(it.name, hash, DownloadState.PAUSED)
        }
        revisions.walkTopDown().filter { it.isFile }.forEach { requireHash(it.boundedBytes(64).decodeToString()) }
        collectGarbage()
        transfer.recover()
    }

    @Synchronized override fun close() {
        if (closed) return
        check(!installing)
        check(leases.isEmpty()) { "Release renderer leases before closing store" }
        closed = true
        ownership.release()
        owner.close()
    }
}

class PackLease internal constructor(val pack: StoredPack, private val release: () -> Unit) : Closeable {
    private var closed = false
    @Synchronized override fun close() {
        if (!closed) { closed = true; release() }
    }
}
