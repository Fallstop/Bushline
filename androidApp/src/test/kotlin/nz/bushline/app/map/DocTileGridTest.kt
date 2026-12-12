package nz.bushline.app.map

import java.io.ByteArrayInputStream
import java.io.File
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.shared.doc.DocHut
import nz.bushline.shared.doc.DocTrack
import nz.bushline.shared.geo.LatLon
import org.junit.Assert.*
import org.junit.Test

class DocTileGridTest {
    private val asset = "M-100"

    // Read the wire format independently. Lengths, commands, dictionaries and signed deltas all matter.
    private class Wire(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        fun uint(): Int {
            var value = 0
            for (shift in 0..28 step 7) {
                val c = read()
                check(c >= 0)
                value = value or ((c and 127) shl shift)
                if (c < 128) return value
            }
            error("Bad varint")
        }
        fun signed() = uint().let { (it ushr 1) xor -(it and 1) }
        fun fields(number: Int): List<ByteArray> = buildList {
            while (available() > 0) {
                val tag = uint()
                when (tag and 7) {
                    0 -> uint()
                    2 -> {
                        val n = uint()
                        check(n <= available())
                        if (tag ushr 3 == number) add(readNBytes(n)) else skip(n.toLong())
                    }
                    else -> error("Unknown tag $tag")
                }
            }
        }
    }

    private fun decode(tile: ByteArray) = Wire(tile).fields(3).flatMap { layer ->
        val keys = Wire(layer).fields(3).map { it.decodeToString() }
        val values = Wire(layer).fields(4).map { Wire(it).fields(1).singleOrNull()?.decodeToString() ?: "true" }
        Wire(layer).fields(2).map { feature ->
            val tags = Wire(Wire(feature).fields(2).single())
            val props = buildMap { while (tags.available() > 0) put(keys[tags.uint()], values[tags.uint()]) }
            val points = Wire(Wire(feature).fields(4).single())
            val lines = mutableListOf<MutableList<Pair<Int, Int>>>()
            var x = 0; var y = 0
            while (points.available() > 0) {
                val command = points.uint()
                check(command == 9 || command and 7 == 2)
                if (command == 9) lines.add(mutableListOf())
                repeat(command ushr 3) {
                    x += points.signed()
                    y += points.signed()
                    lines.last().add(x to y)
                }
            }
            props to lines
        }
    }

    @Test fun bothEndsOutsideAndExitAndReEntryAreClippedSeparately() {
        val mvt = DocMvt("doc-tracks", false)
        mvt.edge(-30_000,100,50_000,100)
        mvt.edge(50_000,100,50_000,200)
        mvt.edge(50_000,200,-30_000,200)
        mvt.finish(asset,"Waiōhine",2,true)
        val (props, parts) = decode(mvt.tile()).single()
        assertEquals(mapOf("assetId" to asset, "name" to "Waiōhine", "closed" to "true", "class" to "route"), props)
        assertEquals(listOf(listOf(-2048 to 100, 10240 to 100), listOf(10240 to 200, -2048 to 200)), parts)
    }

    @Test fun longCommandsAliasesAndDegenerateEdges() {
        val mvt = DocMvt("doc-tracks", false)
        for (i in 0 until 4000) mvt.edge(i,i,i+1,i+1)
        mvt.finish("1", "a".repeat(521), 1, false)
        mvt.edge(-3000,0,-3000,1)
        mvt.edge(0,0,0,0)
        mvt.finish("absent", "Outside", 0,false)
        mvt.edge(0,0,1,-1)
        mvt.finish("2","Next",0,false)
        val features = decode(mvt.tile())
        assertEquals(2, features.size)
        assertEquals("a".repeat(521), features.first().first["name"])
        assertFalse("closed" in features.first().first)
        assertEquals(4001, features.first().second.single().size)
        assertEquals(listOf(0 to 0,1 to -1),features.last().second.single())
    }

    @Test fun labelsAndGeometryMeetAtTheDateLineAndSpanningRowsNeverDuplicateAShape() {
        val start = LatLon(.1,179.98)
        val end = LatLon(-.1,-179.98)
        val track = DocTrack("doc:$asset", asset, "East", listOf(listOf(start, end)), emptyMap(),null,false)
        val hut = DocHut("doc:h","h","Hut", LatLon(.01,179.9999), null, emptyMap())
        val data = DocSnapshot(listOf(track),listOf(hut),emptyList(),File("unused"),File("unused"),null,"1",null,"DOC")
        for (name in listOf("doc-tracks","doc-huts")) {
            val grid = DocTileGrid(name,data)
            assertEquals(0,grid.tile(8,128,127).size)
            val west = decode(grid.tile(8,255,127)).single()
            val east = decode(grid.tile(8,0,127)).single()
            assertEquals(west.first,east.first)
            assertEquals(west.second.single().map { (x,y) -> x-8192 to y }, east.second.single())
        }
    }
}
