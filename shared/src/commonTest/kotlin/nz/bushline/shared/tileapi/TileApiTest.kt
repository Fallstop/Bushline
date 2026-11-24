package nz.bushline.shared.tileapi

import kotlin.test.*

class TileApiTest {
    private val h = "a".repeat(64)
    private fun release(id: String = "r1") = """{"schemaVersion":1,"release":"$id","published":"2026-11-01T00:00:00Z","retained":[],"layers":[{"id":"aerial","url":"/v1/r/$id/layers/aerial.json","sha256":"$h","bytes":12}]}""".encodeToByteArray()
    @Test fun releaseValidation() {
        assertEquals("r1", Release.parse(release()).id)
        listOf("../x", "R1", "a".repeat(65)).forEach { assertFails { Release.parse(release(it)) } }
        assertFails { Release.parse(ByteArray(JSON_LIMIT + 1)) }
        assertFails { Release.parse(byteArrayOf(0xff.toByte())) }
        assertFails { Release.parse(release().decodeToString().replace(h, h.uppercase().replace('A','G')).encodeToByteArray()) }
    }
    @Test fun aHashIsSixtyFourLowercaseHexDigitsAndNothingElse() {
        val good = "0123456789abcdef".repeat(4)
        assertEquals(good, hash(good))
        for (bad in listOf("", good.dropLast(1), good + "0", good.uppercase(), good.replaceRange(10, 11, "g"), good.replaceRange(0, 1, "٣"),
            good.replaceRange(63, 64, "\n"), " $good")) {
            assertFailsWith<IllegalArgumentException>(bad) { hash(bad) }
        }
    }
    @Test fun coordinatesAndBounds() {
        assertNull(Tile(0, 0, 0).cell(12))
        assertEquals(4017 to 2559, Tile(18, 257088, 163817).cell(12))
        assertEquals(3 to 2, Tile(2, 3, 2).cell(2))
        assertFails { Tile(27, 0, 0) }; assertFails { Tile(2, 4, 0) }; assertFails { Tile(2, 0, -1) }
        assertFails { Bounds(179.0, -40.0, 170.0, -30.0) }
        assertFails { Bounds(170.0, Double.NaN, 179.0, -30.0) }
    }
    @Test fun bytePlanningAndDedupe() {
        val a = Blob(h, 12); val b = Blob("b".repeat(64), 20)
        val plan = DownloadPlan(listOf(a, b), listOf(b), setOf("old"))
        assertEquals(32, plan.totalBytes); assertEquals(20, plan.downloadBytes)
        assertFails { Blob("A".repeat(64), 10) }; assertFails { Blob(h, 0) }
        assertFails { DownloadPlan(listOf(Blob(h, Long.MAX_VALUE), b), emptyList(), emptySet()).totalBytes }
    }
}
