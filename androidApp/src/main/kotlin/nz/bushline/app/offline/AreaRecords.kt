package nz.bushline.app.offline

import kotlinx.serialization.json.*
import nz.bushline.app.download.DurableFiles
import nz.bushline.shared.tileapi.*
import nz.bushline.shared.offline.AreaQuotes
import java.io.File

/**
 * What the user chose for an area, beside the store's receipt: the store knows objects and
 * metadata, not names or the frame they were drawn from.
 */
data class AreaRecord(
    val id: String,
    val name: String,
    val ring: List<Point>,
    val layers: Set<String>,
    val created: Long,
    /** The user wants this downloading; a system stop (network, quota) leaves it set. */
    val wanted: Boolean,
    /** Next revision number; revisions are immutable in the store, so every install takes a new one. */
    val next: Int = 1,
    /** An update to the current release was asked for but has not been prepared in the store yet. */
    val updateRequested: Boolean = false,
    /** The accepted quote until the transfer has its own durable receipt. */
    val pendingTiles: List<TileReceipt> = emptyList(),
) {
    fun tilesFor(indices: List<CellIndex>, previous: List<TileReceipt>): List<TileReceipt> =
        pendingTiles.ifEmpty { previous }.mapNotNull { tiles ->
            val index = indices.firstOrNull { it.layer.id == tiles.layer.id } ?: return@mapNotNull null
            val overview = tiles.parts.keys.all { it.z < index.layer.cellZoom }
            tiles.forWindow(TileWindow.find(index, ring, overviewOnly = overview, limit = maxOf(TileWindow.LIMIT, tiles.parts.size)))
        }

    fun plan(indices: List<CellIndex>, installed: Set<String>, previous: Set<String>, tiles: List<TileReceipt>): DownloadPlan =
        if (tiles.isEmpty()) AreaPlanner.plan(indices, ring, AreaQuotes.ALL_ZOOMS, installed, previous)
        else requireNotNull(AreaQuotes.prepare(indices, ring, installed).withTiles(tiles).select(layers, previous).plan)
}

/** One small JSON file per area, written atomically. Synchronous IO. */
class AreaRecords(private val dir: File, private val disk: DurableFiles = DurableFiles()) {
    init { check(dir.isDirectory || dir.mkdirs()) }

    fun load(): Map<String, AreaRecord> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(".json") }
        .mapNotNull { f -> runCatching { parse(f.readBytes().decodeToString()) }.getOrNull() }
        .associateBy { it.id }

    fun save(r: AreaRecord) = disk.write(File(dir, "${r.id}.json"), encode(r).toByteArray())
    fun delete(id: String) = disk.delete(File(dir, "$id.json"))

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,63}")

        /** Areas made with the raster Topo50 want Topo: that is now the vector Topo, offered as their update. */
        fun migrateLayer(id: String) = if (id in RETIRED_LAYERS) TOPO_LAYER else id

        fun newId(now: Long, random: Long): String = "a" + now.toString(36) + "-" + (random and 0xffffff).toString(36)

        fun encode(r: AreaRecord): String = buildJsonObject {
            put("v", 1); put("id", r.id); put("name", r.name); put("created", r.created)
            put("wanted", r.wanted); put("next", r.next); put("updateRequested", r.updateRequested)
            if (r.pendingTiles.isNotEmpty()) putJsonArray("tileSets") { r.pendingTiles.forEach { add(it.json()) } }
            putJsonArray("layers") { r.layers.sorted().forEach { add(it) } }
            putJsonArray("ring") { r.ring.forEach { p -> addJsonArray { add(p.lon); add(p.lat) } } }
        }.toString()

        fun parse(text: String): AreaRecord {
            val o = Json.parseToJsonElement(text).jsonObject
            require(o.getValue("v").jsonPrimitive.int == 1)
            val id = o.getValue("id").jsonPrimitive.content.also { require(ID.matches(it)) }
            val ring = o.getValue("ring").jsonArray.map { val a = it.jsonArray; Point(a[0].jsonPrimitive.double, a[1].jsonPrimitive.double) }
            require(ring.size >= 3)
            return AreaRecord(
                id, o.getValue("name").jsonPrimitive.content, ring,
                o.getValue("layers").jsonArray.map { migrateLayer(it.jsonPrimitive.content) }.toSet(),
                o.getValue("created").jsonPrimitive.long, o.getValue("wanted").jsonPrimitive.boolean,
                o.getValue("next").jsonPrimitive.int, o["updateRequested"]?.jsonPrimitive?.boolean ?: false,
                o["tileSets"]?.let { TileReceipt.readAll(it.jsonArray) }
                    ?: listOfNotNull(o["heights"]?.let { TileReceipt.parse(it.jsonObject, legacyTerrain = true) }),
            )
        }
    }
}
