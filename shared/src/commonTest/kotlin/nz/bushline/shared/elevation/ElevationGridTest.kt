package nz.bushline.shared.elevation

import kotlin.test.*

internal val testProvenance = ElevationProvenance("analytic", "analytic", "https://example.test/source",
    "Synthetic test", "https://example.test/licence", "not captured", "analytic values", "0".repeat(64), "1".repeat(64))

internal fun grid(
    width: Int = 3,
    rows: Int = 3,
    values: IntArray = IntArray(width * rows) { it * 100 },
    missing: Set<Int> = emptySet(),
    spec: ElevationGridSpec = ElevationGridSpec(width, rows, 173.0, -41.0, 173.002, -40.998, 0.1),
): ElevationGrid {
    val bytes = ByteArray(values.size * 2)
    val mask = ByteArray((values.size + 7) / 8)
    values.forEachIndexed { i, value ->
        bytes[i * 2] = value.toByte()
        bytes[i * 2 + 1] = (value shr 8).toByte()
        if (i !in missing) mask[i / 8] = (mask[i / 8].toInt() or (1 shl (i % 8))).toByte()
    }
    return ElevationGrid(spec, testProvenance, bytes, mask)
}

class ElevationGridTest {
    @Test fun littleEndianSignedHeightsSouthFirstAndLsbMask() {
        val grid = grid(values = intArrayOf(-32768, -1, 0, 256, 512, 1024, 32767, 10, 20), missing = setOf(7))
        assertEquals(-3276.8, grid.sample(173.0, -41.0)!!, 1e-10)
        assertEquals(-0.1, grid.sample(173.001, -41.0)!!, 1e-10)
        assertEquals(0.0, grid.sample(173.002, -41.0))
        assertEquals(3276.7, grid.sample(173.0, -40.998)!!, 1e-10)
        assertEquals(2.0, grid.sample(173.002, -40.998))
        assertNull(grid.sample(173.001, -40.998))
        assertEquals(8, grid.validPosts)
    }

    @Test fun bilinearAndEveryPositiveWeightCorner() {
        assertEquals(20.0, grid().sample(173.0005, -40.9995)!!, 1e-7)
        for (missing in listOf(0, 1, 3, 4)) {
            assertNull(grid(missing = setOf(missing)).sample(173.0005, -40.9995))
        }
        val onlySouth = grid(missing = (3..8).toSet())
        assertEquals(5.0, onlySouth.sample(173.0005, -41.0)!!, 1e-7)
        assertNull(onlySouth.sample(173.0005, -40.999999))
        val onlyCorner = grid(missing = (0..7).toSet())
        assertEquals(80.0, onlyCorner.sample(173.002, -40.998))
        assertNull(onlyCorner.sample(173.001999, -40.998))
    }

    @Test fun invalidOutsideAndExactBoundaries() {
        val grid = grid()
        for ((lon, lat) in listOf(173.0 to -41.00000001, 173.00200001 to -40.999,
            172.99999999 to -41.0, 173.0 to -40.99799999, Double.NaN to -41.0,
            173.0 to Double.NaN, Double.POSITIVE_INFINITY to -41.0, 173.0 to Double.NEGATIVE_INFINITY)) {
            assertNull(grid.sample(lon, lat))
        }
        assertEquals(0.0, grid.sample(173.0, -41.0))
        assertEquals(20.0, grid.sample(173.002, -41.0))
        assertEquals(60.0, grid.sample(173.0, -40.998))
        assertFailsWith<IllegalArgumentException> { Nzgd2000Position(Double.NaN, 0.0) }
        assertFailsWith<IllegalArgumentException> { Nzgd2000Position(181.0, 0.0) }
    }

    @Test fun malformedMetadataLengthsPaddingAndOwnership() {
        val spec = grid().spec
        val mutations: List<() -> ElevationGridSpec> = listOf(
            { spec.copy(width = 1) }, { spec.copy(width = Int.MAX_VALUE) },
            { spec.copy(width = 4096, heightRows = 4096) }, { spec.copy(heightRows = -1) },
            { spec.copy(west = Double.NaN) }, { spec.copy(east = spec.west) },
            { spec.copy(north = Double.POSITIVE_INFINITY) }, { spec.copy(south = -91.0) },
            { spec.copy(scaleMetres = 0.0) }, { spec.copy(scaleMetres = Double.NaN) },
            { spec.copy(scaleMetres = Double.MAX_VALUE) }, { spec.copy(encoding = "<f4") },
            { spec.copy(encoding = "<i4") }, { spec.copy(byteOrder = "big") },
            { spec.copy(rowOrder = "north-to-south") }, { spec.copy(maskEncoding = "MSB-first") },
            { spec.copy(horizontalCrs = "EPSG:4326") }, { spec.copy(verticalCrs = "EPSG:4959") },
        )
        mutations.forEach { assertFailsWith<IllegalArgumentException> { it() } }
        for (size in listOf(0, 17, 19)) assertFailsWith<IllegalArgumentException> {
            ElevationGrid(spec, testProvenance, ByteArray(size), byteArrayOf(-1, 1))
        }
        for (mask in listOf(byteArrayOf(), byteArrayOf(-1), byteArrayOf(-1, 1, 0), byteArrayOf(-1, 3))) {
            assertFailsWith<IllegalArgumentException> { ElevationGrid(spec, testProvenance, ByteArray(18), mask) }
        }
        val bytes = ByteArray(18)
        val mask = byteArrayOf(-1, 1)
        val owned = ElevationGrid(spec, testProvenance, bytes, mask)
        bytes[0] = 100
        mask[0] = 0
        assertEquals(0.0, owned.sample(173.0, -41.0))
    }
}
