package nz.bushline.app.imagery

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/** Small synthetic PMTiles archives and manifests, so imagery logic is tested without the local pack. */
object ImageryFixtures {
    val repoRoot: File = File(System.getProperty("user.dir")).parentFile
    val committedManifest = File(repoRoot, "data/native-imagery/manifest.json")

    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Tiles must be given in tile-id order; identical consecutive bodies become one run. */
    fun archive(tiles: List<Triple<Int, Long, Long>>, bodies: List<ByteArray>, gzip: Boolean = true, tileType: Int = 5): ByteArray {
        data class E(val id: Long, val off: Long, val len: Int, var run: Long)
        val entries = mutableListOf<E>()
        val data = ByteArrayOutputStream()
        tiles.zip(bodies).forEachIndexed { i, (t, b) ->
            val id = PmTilesIndex.tileId(t.first, t.second, t.third)
            val last = entries.lastOrNull()
            if (last != null && last.id + last.run == id && b.contentEquals(bodies[i - 1])) last.run++
            else { entries += E(id, data.size().toLong(), b.size, 1); data.write(b) }
        }
        val dir = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x >= 0x80) { dir.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; dir.write(x.toInt()) }
        varint(entries.size.toLong())
        var prev = 0L
        entries.forEach { varint(it.id - prev); prev = it.id }
        entries.forEach { varint(it.run) }
        entries.forEach { varint(it.len.toLong()) }
        entries.forEachIndexed { i, e -> varint(if (i > 0 && e.off == entries[i - 1].off + entries[i - 1].len) 0 else e.off + 1) }
        val root = if (gzip) ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(dir.toByteArray()) } }.toByteArray() else dir.toByteArray()
        val h = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
        h.put("PMTiles".toByteArray()).put(3)
        h.putLong(127).putLong(root.size.toLong()) // root
        h.putLong(127L + root.size).putLong(0) // metadata
        h.putLong(127L + root.size).putLong(0) // leaves
        h.putLong(127L + root.size).putLong(data.size().toLong()) // tile data
        h.putLong(tiles.size.toLong()).putLong(entries.size.toLong()).putLong(entries.size.toLong())
        h.put(1).put(if (gzip) 2 else 1).put(1).put(tileType.toByte())
        h.put(tiles.minOf { it.first }.toByte()).put(tiles.maxOf { it.first }.toByte())
        return h.array() + root + data.toByteArray()
    }

    /** A manifest in the committed schema describing [archive]; the probe is tile (1, 0, 0) with [alpha]. */
    fun manifest(archive: ByteArray, probe: ByteArray, alpha: ByteArray, minZoom: Int = 0, maxZoom: Int = 1) = """
        {"manifestVersion":1,"packId":"t","revision":"r1","label":"Test aerial","kind":"aerial-imagery",
         "object":{"localPath":"data/native-imagery/objects/${sha(archive)}.pmtiles","bytes":${archive.size},"sha256":"${sha(archive)}",
           "format":"pmtiles","archiveVersion":3,"tileType":"avif","tileCompression":"none","tileSizePx":512,"styleTileSize":256,
           "minZoom":$minZoom,"maxZoom":$maxZoom,"bbox":[173.04,-40.968,173.07,-40.945]},
         "source":{"title":"Tasman 0.25m Rural Aerial Photos (2024-2025)","kind":"aerial photographs","license":"CC-BY-4.0",
           "resolutionMetres":0.25,"captureNz":"6 December 2024 – 27 March 2025"},
         "projection":{"z18GroundMetresPerPx":0.2255,"datum":"null transform"},
         "coverage":{"validCoverage":{"type":"Polygon","coordinates":[[[173.04,-40.968],[173.07,-40.968],[173.07,-40.945],[173.04,-40.945],[173.04,-40.968]]]},
           "areaSquareMetresMercator":11322720.4},
         "attribution":"© test","probe":{"z":1,"x":0,"y":0,"sha256":"${sha(probe)}","bytes":${probe.size},"width":2,"height":2,
           "opaquePixels":${alpha.count { it == 0xFF.toByte() }},"alphaSha256":"${sha(alpha)}"},
         "colourChecks":[{"name":"blue","lon":173.06,"lat":-40.95,"rgb":[63,120,130]}]}
    """.trimIndent()
}
