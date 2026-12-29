package nz.bushline.app.tileapi

import nz.bushline.app.imagery.PmTilesIndex
import nz.bushline.app.download.boundedBytes
import nz.bushline.shared.tileapi.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.GZIPInputStream

object ApiOrigin {
    fun validate(origin: String, debug: Boolean): String {
        val u = URI(origin)
        require((u.scheme == "https" && !u.host.isNullOrBlank() && u.rawUserInfo == null &&
            u.rawPath.orEmpty().isEmpty() && u.rawQuery == null && u.rawFragment == null) ||
            (debug && origin == "http://127.0.0.1:8088")) { "Invalid API origin" }
        return origin
    }
}
data class InstalledTile(
    val bytes: ByteArray?, val format: String, val compression: String,
    /** Basemaps can borrow another edition. Numeric profiles must retain their survey provenance. */
    val fallback: CellIndex? = null,
) {
    fun matches(index: CellIndex, tile: Tile): Boolean {
        val other = fallback ?: return true
        val shift = tile.z - index.layer.cellZoom
        if (shift < 0 || other.layer.cellZoom != index.layer.cellZoom) return false
        val x = tile.x shr shift
        val y = tile.y shr shift
        val expected = index.cellAt(x, y) ?: return false
        return other.cellAt(x, y)?.archive?.blob == expected.archive.blob
    }
}
fun interface InstalledTiles { fun resolve(release: String, layer: String, tile: Tile): InstalledTile? }

/** Application interceptor runs before the evictable HTTP cache. Offline misses never reach DNS. */
class TileInterceptor(
    private val origin: String,
    private val installed: InstalledTiles,
    /** Whether live tiles may be fetched at all when the network is up, i.e. an origin is configured. */
    private val online: () -> Boolean,
    /** HTTPS hosts of tile layers the user added themselves; fetched live only, never installed. */
    private val userHosts: () -> Set<String> = { emptySet() },
    /** Any internet at all; user layers don't depend on a Bushline origin being configured. */
    private val networkUp: () -> Boolean = online,
    /**
     * Told of each tile answered empty because it could not be had, so the map can be reloaded once the network
     * is back. The flag says the network was down at the time, as opposed to a fetch that failed while it was up.
     */
    private val missed: (networkDown: Boolean) -> Unit = {},
) : Interceptor {
    private val trusted = origin.toHttpUrl()
    private val route = Regex("/v1/r/([a-z0-9][a-z0-9._-]{0,63})/t/([a-z0-9][a-z0-9._-]{0,63})/(\\d+)/(\\d+)/(\\d+)")
    override fun intercept(chain: Interceptor.Chain): Response {
        // A reload generation's URL fragment must not reach OkHttp: its cache key includes the fragment.
        val request = chain.request().let { r -> if (r.url.fragment == null) r else r.newBuilder().url(r.url.newBuilder().fragment(null).build()).build() }
        if (request.url.scheme == "https" && request.url.host != trusted.host && request.url.host in userHosts()) {
            if (!networkUp()) return offlineMiss(request, false)
            return fetch(chain, request)
        }
        if (request.url.scheme != trusted.scheme || request.url.host != trusted.host || request.url.port != trusted.port) throw IOException("Unexpected tile origin")
        val match = route.matchEntire(request.url.encodedPath) ?: run {
            // The client also serves pack ranges, photos and live reports.
            if (!networkUp()) throw IOException("No network")
            return chain.proceed(request)
        }
        if (request.url.query != null) throw IOException("Unexpected tile query")
        val (release, layer, zs, xs, ys) = match.destructured
        val tile = try { Tile(zs.toInt(), xs.toInt(), ys.toInt()) } catch (e: Exception) { throw IOException("Invalid tile", e) }
        val local = installed.resolve(release, layer, tile)
        val profile = request.tag(CellIndex::class.java)
        if (local != null && (profile == null || local.matches(profile, tile))) {
            val bytes = local.bytes?.let { if (local.compression == "gzip") gunzip(it) else it }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (bytes == null) 204 else 200).message("Installed tile")
                .body((bytes ?: byteArrayOf()).toResponseBody(contentType(local.format).toMediaType())).build()
        }
        // An installed tile should never need a system network lookup. Snapshot connectivity
        // before the cache lookup so a network change cannot swallow the reload.
        val up = networkUp()
        // Explicit gzip header means OkHttp does not transparently decode; normalize here on every path.
        val gzip = request.newBuilder().header("Accept-Encoding", "gzip").build()
        // Offline, the HTTP cache still holds tiles seen online, whatever reload generation MapLibre asked for.
        if (!(up && online())) return cached(chain, gzip)?.let(::decoded) ?: offlineMiss(request, up, layer)
        return decoded(fetch(chain, gzip, layer))
    }

    private fun decoded(response: Response): Response {
        if (response.header("Content-Encoding")?.equals("gzip", true) != true) return response
        return response.use { r -> r.newBuilder().removeHeader("Content-Encoding").removeHeader("Content-Length")
            .body(gunzip(r.body!!.bytes()).toResponseBody(r.body!!.contentType())).build() }
    }

    /** FORCE_CACHE never touches the network; OkHttp answers 504 when the tile is not cached. */
    private fun cached(chain: Interceptor.Chain, request: Request): Response? = try {
        chain.proceed(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build()).takeIf { it.code != 504 || run { it.close(); false } }
    } catch (e: IOException) { if (chain.call().isCanceled()) throw e; null }
    /**
     * MapLibre 13.7.1 never retries a tile whose request threw, but such a tile also never counts as
     * loaded, so the map never reports idle. A 404 is "no data here" to MapLibre: the tile loads empty and
     * idle fires. no-store keeps it out of every cache, so a later request asks again.
     */
    private fun offlineMiss(request: Request, up: Boolean, layer: String? = null): Response {
        // With the network up and no fetch tried (no origin configured) a reload cannot help.
        if (!up) missed(true)
        return empty(request, layer)
    }

    /**
     * The OSM map's sea is the colour behind it, so there a missing tile must not be empty: it holds one square
     * in the layer [MISSING], which the style draws as paper. MapLibre keeps every 200 whatever no-store says;
     * must-revalidate makes it ask again for the tile, and only once it is wanted again.
     */
    private fun empty(request: Request, layer: String?): Response {
        val answer = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Unavailable offline")
        return if (layer == "osm") answer.code(200).header("Cache-Control", "no-store, must-revalidate")
            .body(MISSING_TILE.toResponseBody(contentType("mvt").toMediaType())).build()
        else answer.code(OFFLINE_MISS).header("Cache-Control", "no-store").body(byteArrayOf().toResponseBody(null)).build()
    }

    /**
     * A network failure becomes an empty tile too, so the map still reaches idle; it is not retried either way.
     * The body is read here, inside the guard: proceed() returns at the headers, and a body cut off later
     * would otherwise fail in MapLibre exactly as an offline miss used to.
     */
    private fun fetch(chain: Interceptor.Chain, request: Request, layer: String? = null): Response = try {
        chain.proceed(request).use { r -> r.newBuilder().body(r.body!!.bytes().toResponseBody(r.body!!.contentType())).build() }
    } catch (e: IOException) { if (chain.call().isCanceled()) throw e; missed(!networkUp()); empty(request, layer) }

    private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { input ->
        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
        while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= 32 * 1024 * 1024); out.write(buffer, 0, n) }
        out.toByteArray()
    }
    private fun contentType(format: String) = if (format == "mvt") "application/vnd.mapbox-vector-tile" else "image/$format"

    companion object {
        const val OFFLINE_MISS = 404
        const val MISSING = "missing"
        /** A vector tile of extent 4096 whose one polygon reaches 64 past every edge, as tiles from the server do. */
        private val MISSING_TILE = "1a2278020a076d697373696e6712121803220e097f7f1a804200008042ff41000f288020".hexToByteArray()
    }
}

fun tileHttpClient(cacheDirectory: File, origin: String, installed: InstalledTiles, online: () -> Boolean,
    userHosts: () -> Set<String> = { emptySet() }, networkUp: () -> Boolean = online, missed: (Boolean) -> Unit = {}): OkHttpClient =
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .dispatcher(Dispatcher().apply {
            // All map layers share one origin; five default slots serialize visible tile batches.
            maxRequests = 12
            maxRequestsPerHost = 12
        })
        .cache(Cache(cacheDirectory, 128L * 1024 * 1024))
        .addInterceptor(TileInterceptor(origin, installed, online, userHosts, networkUp, missed)).build()

/** Callers hold archive leases throughout resolve; file readers cannot outlive the callback. */
class ArchiveTiles(candidates: () -> List<InstalledLayer>) : InstalledTiles {
    data class InstalledLayer(
        val index: CellIndex, val published: String, val files: Map<String, File>, val tiles: TileReceipt? = null,
        val packed: Map<String, nz.bushline.app.download.TilePart> = emptyMap(),
    )
    // The leased snapshot is immutable. Group it once instead of sorting and
    // parsing publication timestamps again for every visible tile.
    private val layers = candidates().groupBy { it.index.layer.id }.mapValues { (_, choices) ->
        choices.sortedByDescending { runCatching { java.time.Instant.parse(it.published) }.getOrDefault(java.time.Instant.EPOCH) }
    }
    /** Prefer the edition with the most terrain already on disk. Several
     * saved areas with the same edition can jointly cover the route. Ties
     * favour the active release, then the newest available publication. */
    fun profileIndex(live: CellIndex, route: () -> List<Tile>): CellIndex {
        val choices = layers[live.layer.id] ?: return live
        if (choices.all { it.index.layer.release == live.layer.release }) return live
        val sample = route()
        if (sample.isEmpty()) return live
        var winner = live
        var best = 0
        for ((edition, group) in choices.groupBy { it.index.layer.release }) {
            val index = group.first().index
            if (index.layer.maxZoom != live.layer.maxZoom || index.layer.cellZoom != live.layer.cellZoom ||
                nz.bushline.shared.elevation.DemEncoding.of(index.layer) == null) continue
            val shift = index.layer.maxZoom - index.layer.cellZoom
            val score = sample.count { t ->
                val cell = index.cellAt(t.x shr shift, t.y shr shift) ?: return@count false
                group.any { item ->
                    val part = item.tiles?.parts?.get(t)
                    (part != null && (part.sha256 in item.files || part.sha256 in item.packed)) || cell.archive.blob.sha256 in item.files
                }
            }
            if (score > best || score == best && edition == live.layer.release) {
                winner = if (edition == live.layer.release) live else index
                best = score
            }
        }
        return winner
    }

    private val indexes = LinkedHashMap<File, PmTilesIndex>(16, 0.75f, true)
    @Synchronized private fun index(file: File): PmTilesIndex = indexes[file] ?: PmTilesIndex.open(file).also {
        if (indexes.size >= 32) indexes.remove(indexes.keys.first())
        indexes[file] = it
    }
    override fun resolve(release: String, layer: String, tile: Tile): InstalledTile? {
        val choices = layers[layer] ?: return null
        for (pass in 0..1) for (candidate in choices) {
            val l = candidate.index.layer
            val authoritative = l.release == release
            if (authoritative != (pass == 0) || tile.z !in l.minZoom..l.maxZoom) continue
            val parts = candidate.tiles?.parts
            if (parts != null && tile in parts) {
                val blob = parts[tile]
                if (blob == null) {
                    if (authoritative) return InstalledTile(null, l.format, l.compression)
                    continue
                }
                val data = candidate.packed[blob.sha256]?.read()
                    ?: candidate.files[blob.sha256]?.boundedBytes(blob.bytes.toInt()) ?: continue
                check(data.size.toLong() == blob.bytes) { "Incomplete map tile" }
                return InstalledTile(data, l.format, l.compression, if (authoritative) null else candidate.index)
            }
            // A tile outside the saved window can still be covered by another area.
            val shift = tile.z - l.cellZoom
            val archive = if (shift < 0) {
                l.overview ?: if (authoritative) return InstalledTile(null, l.format, l.compression) else continue
            } else {
                val cell = candidate.index.cellAt(tile.x shr shift, tile.y shr shift)
                if (cell == null || tile.z !in cell.archive.minZoom..cell.archive.maxZoom) {
                    if (authoritative) return InstalledTile(null, l.format, l.compression) else continue
                }
                cell.archive
            }
            val file = candidate.files[archive.blob.sha256] ?: continue
            val pm = index(file)
            require(pm.header.tileCompression == if (l.compression == "gzip") 2 else 1)
            val bytes = pm.tile(tile.z, tile.x.toLong(), tile.y.toLong())
            if (bytes == null && !authoritative) continue
            return InstalledTile(bytes, l.format, l.compression, if (authoritative) null else candidate.index)
        }
        return null
    }
}
