package nz.bushline.shared.tileapi

import kotlinx.serialization.json.*

/** Only these release layers have known, byte-verifiable tile representations.
 * A border protects labels near the edge of a vector tile. One source pixel is
 * sufficient for bilinear terrain sampling. Keep the published bytes unchanged. */
enum class TileLayer(
    val id: String, val format: String, val mime: String, val border: Int,
    val maxZoom: Int, val compression: String = "none",
) {
    TERRAIN("elevation", "webp", "image/webp", 1, 16),
    STREETS("osm", "mvt", "application/vnd.mapbox-vector-tile", 128, 16, "gzip"),
    SATELLITE("satellite", "avif", "image/avif", 32, 16),
    AERIAL("aerial", "avif", "image/avif", 16, 18);

    fun accepts(l: Layer) = l.id == id && l.format == format && l.compression == compression && l.maxZoom <= maxZoom

    fun path(release: String, t: Tile): String {
        require(t.z <= maxZoom)
        return "/v1/r/${identity(release)}/t/$id/${t.z}/${t.x}/${t.y}"
    }
}

/**
 * Choose tiles under the ring as one bounded operation per layer. A broad
 * selection can still replace the (often much larger) national overview
 * while retaining its original detail archives.
 */
data class TileWindow(val layer: TileLayer, val release: String, val archives: Set<String>, val tiles: Set<Tile>) {
    companion object {
        const val LIMIT = 96
        const val PAGED_LIMIT = 2048
        const val MAX_BYTES = 4L shl 20

        fun parent(index: CellIndex, tile: Tile): Blob? {
            val l = index.layer
            val shift = tile.z - l.cellZoom
            if (tile.z !in l.minZoom..l.maxZoom) return null
            val archive = if (shift < 0) l.overview else index.cellAt(tile.x shr shift, tile.y shr shift)?.archive
            return archive?.takeIf { tile.z in it.minZoom..it.maxZoom }?.blob
        }

        fun find(index: CellIndex, ring: List<Point>, overviewOnly: Boolean = false, limit: Int = LIMIT): TileWindow? {
            require(limit in 1..PAGED_LIMIT)
            val l = index.layer
            val layer = TileLayer.entries.find { it.accepts(l) } ?: return null
            val last = if (overviewOnly) l.overview?.maxZoom ?: return null else l.maxZoom
            val shape = Selection(ring)
            val tiles = linkedSetOf<Tile>()
            val archives = mutableSetOf<String>()
            for (z in l.minZoom..last) {
                val complete = shape.tiles(z, layer.border.toDouble() / l.tileSize, limit) { tile ->
                    parent(index, tile)?.let { archive ->
                        archives.add(archive.sha256)
                        tiles.add(tile)
                    }
                    tiles.size <= limit && archives.size <= LIMIT
                }
                if (!complete) return null
            }
            return if (tiles.isEmpty()) null else TileWindow(layer, l.release, archives, tiles)
        }
    }
}

/** Where the verified compressed bytes occur in the parent archive. This
 * permits a coalesced GET without changing the identity of any object. */
data class TileSlice(val archive: Blob, val offset: Long) {
    fun fits(bytes: Long) = offset >= 127 && bytes in 1..TileWindow.MAX_BYTES && offset <= archive.bytes - bytes
}

/** A null value means the tile endpoint answered 204. Repeated content is kept
 * once, while all of its coordinates remain addressable. */
data class TileReceipt(val layer: TileLayer, val release: String, val archives: Set<String>, val parts: Map<Tile, Blob?>,
                       val slices: Map<Tile, TileSlice> = emptyMap()) {
    init {
        identity(release)
        val limit = if (slices.isEmpty()) TileWindow.LIMIT else TileWindow.PAGED_LIMIT
        require(archives.size in 1..TileWindow.LIMIT && parts.size in 1..limit)
        if (slices.isNotEmpty()) {
            require(slices.size == parts.values.count { it != null })
            for ((t, span) in slices) require(span.archive.sha256 in archives && span.fits(requireNotNull(parts[t]).bytes))
        }
        archives.forEach(::hash)
        require(parts.all { (tile, blob) -> tile.z <= layer.maxZoom && (blob == null || blob.bytes <= TileWindow.MAX_BYTES) })
    }

    val blobs = parts.values.filterNotNull().distinctBy { it.sha256 }
    init {
        val sizes = blobs.associate { it.sha256 to it.bytes }
        require(parts.values.all { it == null || sizes[it.sha256] == it.bytes })
    }

    /** Every coordinate must be covered by the exact release and parent archives in its receipt. */
    fun matches(index: CellIndex): Boolean {
        if (index.layer.release != release || !layer.accepts(index.layer)) return false
        val parents = mutableSetOf<String>()
        for (t in parts.keys) {
            val archive = TileWindow.parent(index, t) ?: return false
            if (slices[t]?.let { it.archive != archive } == true) return false
            parents.add(archive.sha256)
        }
        return parents == archives
    }

    /** A release can change while the underlying archives stay the same. */
    fun forWindow(window: TileWindow?): TileReceipt? = when {
        window == null || window.layer != layer || window.archives != archives || window.tiles != parts.keys -> null
        window.release == release -> this
        else -> copy(release = window.release)
    }

    fun json() = buildJsonObject {
        put("layer", layer.id)
        put("release", release)
        val keys = archives.sorted()
        putJsonArray("archives") { keys.forEach { add(it) } }
        putJsonArray("tiles") {
            for ((tile, blob) in parts) addJsonArray {
                add(tile.z); add(tile.x); add(tile.y)
                if (blob != null) { add(blob.sha256); add(blob.bytes) }
                slices[tile]?.let { add(keys.indexOf(it.archive.sha256)); add(it.archive.bytes); add(it.offset) }
            }
        }
    }

    companion object {
        fun readAll(array: JsonArray): List<TileReceipt> {
            require(array.size in 1..TileLayer.entries.size)
            return array.map { parse(it.jsonObject) }.also { sets ->
                require(sets.distinctBy { it.layer }.size == sets.size)
                require(sets.all { it.release == sets.first().release })
            }
        }

        fun parse(o: JsonObject, legacyTerrain: Boolean = false): TileReceipt {
            val layer = if (legacyTerrain) TileLayer.TERRAIN else TileLayer.entries.single { it.id == o.s("layer") }
            val rows = o.a("tiles")
            require(rows.size in 1..TileWindow.PAGED_LIMIT)
            val archives = o.a("archives").map { it.jsonPrimitive.content }
            require(archives.size in 1..TileWindow.LIMIT && archives.distinct().size == archives.size)
            val parts = linkedMapOf<Tile, Blob?>()
            val slices = mutableMapOf<Tile, TileSlice>()
            for (row in rows) {
                val a = row.jsonArray
                require(a.size == 3 || a.size == 5 || (a.size == 8 && !legacyTerrain))
                val tile = Tile(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int, a[2].jsonPrimitive.int)
                require(tile !in parts)
                parts[tile] = if (a.size == 3) null else Blob(a[3].jsonPrimitive.content, a[4].jsonPrimitive.long)
                if (a.size == 8) {
                    val hash = requireNotNull(archives.getOrNull(a[5].jsonPrimitive.int))
                    slices[tile] = TileSlice(Blob(hash, a[6].jsonPrimitive.long), a[7].jsonPrimitive.long)
                }
            }
            return TileReceipt(layer, o.s("release"), archives.toSet(), parts, slices)
        }
    }
}
