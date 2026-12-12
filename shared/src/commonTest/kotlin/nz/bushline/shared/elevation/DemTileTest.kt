package nz.bushline.shared.elevation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DemTileTest {
    private val mapbox = DemEncoding(-10000.0, 0.1)

    @Test fun streamedRowsDoNotRoundTheColoursOrFillHoles() {
        val n = 257
        val pixels = IntArray(n*n) { i -> if (i < 65535) 0xff000000.toInt() or (80_000 + i) else (i shl 10) }
        pixels[pixels.lastIndex] = 0xff000000.toInt() or 100_000
        val runs = mutableListOf<Int>()
        val tile = DemTile.decodeRows(n, mapbox) { start, count, target ->
            runs += count
            pixels.copyInto(target, 0, n*start, n*(start + count))
        }
        assertEquals(List(8) { 32 } + 1, runs)
        for (i in pixels.indices) {
            val expected = if (pixels[i] ushr 24 == 255) mapbox.height(pixels[i]).toFloat() else Float.NaN
            assertEquals(expected.toBits(), tile.at(i % n, i / n).toBits())
        }
        assertEquals(0f, tile.at(n - 1, n - 1))
    }

    @Test fun reservedCodeAndOutliersKeepThePreviousRowsAndMissingMask() {
        for (exception in listOf(79_999, 145_535, 0, 0xffffff)) {
            val n = 40
            val pixels = IntArray(n*n) { i -> 0xff000000.toInt() or (90_000 + i) }
            pixels[1329] = 0xff000000.toInt() or exception
            pixels[99] = 0x80ffffff.toInt()
            pixels[1371] = 0
            val tile = DemTile.decode(size = n, argb = pixels, encoding = mapbox)
            for (i in pixels.indices) {
                val height = tile.at(i % n, i / n)
                if (i == 99 || i == 1371) assertTrue(height.isNaN())
                else assertEquals(mapbox.height(pixels[i]).toFloat(), height)
            }
        }
    }
}
