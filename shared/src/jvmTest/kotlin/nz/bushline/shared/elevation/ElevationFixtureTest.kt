package nz.bushline.shared.elevation

import kotlinx.serialization.json.*
import java.io.File
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlin.test.*

class ElevationFixtureTest {
    private val golden = Json.parseToJsonElement(checkNotNull(javaClass.getResourceAsStream(
        "/elevation/anchorage-golden.json")) { "Required small test resource missing" }
        .bufferedReader().use { it.readText() }).jsonObject
    private val product = golden.getValue("product").jsonObject

    @Test fun smallRealPatchesMatchReviewedPythonDecoderWithoutLocalObjects() {
        var valid = 0
        var missing = 0
        var negative = 0
        for (patch in golden.getValue("patches").jsonArray) {
            val obj = patch.jsonObject
            val grid = ElevationGrid(spec(obj.getValue("bounds").jsonArray, 9, 9), provenance(),
                Base64.getDecoder().decode(obj.string("heights")), Base64.getDecoder().decode(obj.string("mask")))
            for (sample in obj.getValue("samples").jsonArray) {
                val row = sample.jsonArray
                val actual = grid.sample(row[0].jsonPrimitive.double, row[1].jsonPrimitive.double)
                if (row[2] == JsonNull) {
                    assertNull(actual, "$row")
                    missing++
                } else {
                    val expected = row[2].jsonPrimitive.double
                    assertNotNull(actual, "$row")
                    assertEquals(expected, actual, 1e-7, "$row")
                    valid++
                    if (expected < 0) negative++
                }
            }
        }
        assertTrue(valid > 100 && missing > 100 && negative > 0)
        assertEquals("EPSG:4167", product.string("horizontalCrs"))
        assertEquals("EPSG:7839", product.string("verticalCrs"))
    }

    @Test fun fullLocalFixtureParityWhenExplicitlyRequested() {
        val reference = System.getenv("BUSHLINE_TERRAIN_REFERENCE") ?: return
        val root = File(checkNotNull(System.getProperty("bushline.repoRoot")))
        val manifest = Json.parseToJsonElement(File(root, "data/anchorage-terrain/manifest.json").readText()).jsonObject
        val canonical = manifest.getValue("grids").jsonArray.single { it.jsonObject.string("id") == "nzvd2016-501-dm" }
        assertEquals(product, canonical, "Golden source identity changed; regenerate and review deliberately")
        assertEquals(golden.string("fixtureId"), manifest.string("fixtureId"))
        assertEquals(golden.string("referenceDecoderSha256"), sha(File(root, "tooling/terrain/decoder.py").readBytes()))
        val spec = spec(golden.getValue("bounds").jsonArray, product.int("width"), product.int("heightRows"))
        val grid = ElevationGrid(spec, provenance(),
            decode(root, product.getValue("height").jsonObject, spec.decodedHeightBytes),
            decode(root, product.getValue("validity").jsonObject, spec.decodedMaskBytes))
        assertEquals(99828, grid.validPosts)
        assertEquals(product.int("validPosts"), grid.validPosts)
        var count = 0
        File(reference).useLines { lines ->
            lines.drop(1).forEach { line ->
                val fields = line.split(',')
                val actual = grid.sample(fields[0].toDouble(), fields[1].toDouble())
                if (fields[2] == "missing") assertNull(actual, line)
                else assertEquals(fields[2].toDouble(), assertNotNull(actual, line), 1e-7, line)
                count++
            }
        }
        assertEquals(spec.postCount + 5000, count)
        println("Full local parity: $count Python queries, ${grid.validPosts} valid posts")
        if (System.getenv("BUSHLINE_ELEVATION_BENCHMARK") == "1") benchmark(grid)
    }

    private fun spec(bounds: JsonArray, width: Int, height: Int) = ElevationGridSpec(
        width, height, bounds[0].jsonPrimitive.double, bounds[1].jsonPrimitive.double,
        bounds[2].jsonPrimitive.double, bounds[3].jsonPrimitive.double,
        product.getValue("scaleMetres").jsonPrimitive.double, product.string("horizontalCrs"),
        product.string("verticalCrs"), product.string("encoding"), product.string("byteOrder"),
    )

    private fun provenance(): ElevationProvenance {
        val attribution = golden.getValue("attribution").jsonObject
        return ElevationProvenance(golden.string("fixtureId"), product.string("id"),
            "https://nz-elevation.s3.ap-southeast-2.amazonaws.com/tasman/abel-tasman-and-golden-bay_2023/dem_1m/2193/collection.json",
            attribution.string("dem"), attribution.string("licenceUrl"), "7–17 August 2023 (NZ)",
            attribution.string("changes") + "; test-only 9x9 patches where applicable",
            product.getValue("height").jsonObject.string("sha256"),
            product.getValue("validity").jsonObject.string("sha256"))
    }

    private fun decode(root: File, record: JsonObject, expected: Int): ByteArray {
        val path = File(root, record.string("localPath")).canonicalFile
        require(path.toPath().startsWith(root.canonicalFile.toPath()))
        require(path.length() == record.int("bytes").toLong())
        val encoded = path.readBytes()
        require(sha(encoded) == record.string("sha256"))
        val decoded = GZIPInputStream(encoded.inputStream()).use { it.readNBytes(expected + 1) }
        require(decoded.size == expected)
        return decoded
    }

    private fun benchmark(grid: ElevationGrid) {
        val lon = DoubleArray(1024) { 173.0 + ((it * 37) % 1000) * 0.0001 }
        val lat = DoubleArray(1024) { -41.02 + ((it * 71) % 1000) * 0.0001 }
        var checksum = 0.0
        repeat(200_000) { checksum += grid.sample(lon[it % 1024], lat[it % 1024]) ?: 0.0 }
        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val id = Thread.currentThread().threadId()
        val allocationAvailable = bean?.isThreadAllocatedMemorySupported == true
        if (allocationAvailable) bean.isThreadAllocatedMemoryEnabled = true
        val before = if (allocationAvailable) bean.getThreadAllocatedBytes(id) else 0
        val start = System.nanoTime()
        repeat(1_000_000) { checksum += grid.sample(lon[it % 1024], lat[it % 1024]) ?: 0.0 }
        val elapsed = System.nanoTime() - start
        val allocated = if (allocationAvailable) bean.getThreadAllocatedBytes(id) - before else null
        println("Elevation sample benchmark: 1000000 queries, ${elapsed / 1e6} ms, " +
            "$allocated allocated bytes, checksum=$checksum; JVM ${System.getProperty("java.version")}")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
}
