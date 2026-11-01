package nz.bushline.app.elevation

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import nz.bushline.shared.elevationpolicy.AnchorageTerrain

class CanonicalTerrainLoaderTest {
    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/elevation/$name"))
    private fun manifest() = resource("manifest.json").use { it.readBytes() }
    private val objects = TerrainObjectResolver { resource(it.objectName) }
    private fun load(bytes: ByteArray = manifest(), resolver: TerrainObjectResolver = objects) =
        CanonicalTerrainLoader.loadGrid(bytes.inputStream(), resolver)
    private fun rejected(reason: ElevationLoadException.Reason? = null, action: () -> Unit) {
        try { action(); fail("Expected bounded rejection") }
        catch (e: ElevationLoadException) { if (reason != null) assertEquals(reason, e.reason) }
    }
    private class Observed(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() { closed = true; super.close() }
    }
    @Test fun canonicalResourceLoadsAndClosesAllStreams() {
        val manifest = Observed(manifest())
        val streams = mutableListOf<Observed>()
        val grid = CanonicalTerrainLoader.loadGrid(manifest) { id ->
            Observed(resource(id.objectName).use { it.readBytes() }).also { streams += it }
        }
        assertTrue(manifest.closed && streams.size == 2 && streams.all { it.closed })
        assertEquals(AnchorageTerrain.spec, grid.spec)
        assertEquals(AnchorageTerrain.provenance, grid.provenance)
        assertEquals(99828, grid.validPosts)
    }
    @Test fun encodedCorruptionSizeAndFailureCloseStreams() {
        for (id in CanonicalTerrainObject.entries) {
            val bytes = resource(id.objectName).use { it.readBytes() }
            for ((changed, reason) in listOf(bytes.copyOf(bytes.size - 1) to ElevationLoadException.Reason.ENCODED_SIZE,
                (bytes + byteArrayOf(0)) to ElevationLoadException.Reason.ENCODED_SIZE,
                bytes.copyOf().apply { this[20] = (this[20].toInt() xor 1).toByte() } to ElevationLoadException.Reason.ENCODED_HASH)) {
                val stream = Observed(changed)
                rejected(reason) { load(resolver = TerrainObjectResolver { if (it == id) stream else resource(it.objectName) }) }
                assertTrue(stream.closed)
            }
        }
    }
    @Test fun ioFailureIsStructuredAndClosed() {
        var closed = false
        val broken = object : java.io.InputStream() {
            override fun read(): Int = throw IOException("fixture IO")
            override fun close() { closed = true }
        }
        rejected(ElevationLoadException.Reason.IO) { CanonicalTerrainLoader.loadGrid(broken, objects) }
        assertTrue(closed)
    }
    @Test fun manifestLimitDepthDuplicatesAndMalformedInputFailBeforeResolver() {
        val noObjects = TerrainObjectResolver { error("Must not open objects") }
        rejected(ElevationLoadException.Reason.ENCODED_SIZE) { load(ByteArray(65537) { 32 }, noObjects) }
        for (bytes in listOf("[".repeat(2000).toByteArray(),
            "{\"fixtureId\":1,\"fixtureId\":2}".toByteArray(), "{broken".toByteArray(),
            byteArrayOf(0xc3.toByte(), 0x28), "{}".toByteArray(), "null".toByteArray())) {
            rejected(ElevationLoadException.Reason.MANIFEST) { load(bytes, noObjects) }
        }
    }
    @Test fun wrongRevisionCandidateCrsEncodingDirectionsLengthsAndAttributionFail() {
        val text = manifest().toString(Charsets.UTF_8)
        val changes = listOf(
            "anchorage-terrain-2026.11.01.1" to "anchorage-terrain-evil",
            "nzvd2016-501-dm" to "nzgd2000-ellipsoidal-501-dm",
            "EPSG:4167" to "EPSG:4326", "EPSG:7839" to "EPSG:4979", "<i2" to "<f4",
            "south-to-north" to "north-to-south", "west-to-east" to "east-to-west",
            "row-major" to "column-major", "least significant bit first" to "most significant bit first",
            "502002" to "2147483647", "31376" to "0", "99828" to "0",
            "CC BY 4.0" to "no attribution", "\"width\": 501" to "\"width\": 9000000",
            AnchorageTerrain.HEIGHT_HASH to "0".repeat(64),
        )
        for ((from, to) in changes) {
            assertTrue(text.contains(from))
            rejected { load(text.replace(from, to).toByteArray(), TerrainObjectResolver { error("Opened invalid manifest") }) }
        }
    }
    @Test fun hostilePathsCannotReachResolver() {
        val text = manifest().toString(Charsets.UTF_8)
        val original = "data/anchorage-terrain/objects/${AnchorageTerrain.HEIGHT_HASH}.bin.gz"
        for (path in listOf("../../secret", "/etc/passwd", "https://evil/a", "objects/other", "data/../secret"))
            rejected { load(text.replace(original, path).toByteArray(), TerrainObjectResolver { error("Opened path") }) }
    }
    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(bytes) }
    }.toByteArray()
    @Test fun boundedGzipRejectsBombTruncationExtraOutputMembersAndCrc() {
        val good = gzip(ByteArray(64) { it.toByte() })
        assertArrayEquals(ByteArray(64) { it.toByte() }, BoundedTerrainBytes.inflate(good, 64))
        for (encoded in listOf(gzip(ByteArray(1_000_000)), good.copyOf(good.size - 1),
            good.copyOf(15), good + byteArrayOf(0), good + good, gzip(ByteArray(65)), gzip(ByteArray(63)),
            good.copyOf().apply { this[lastIndex - 7] = (this[lastIndex - 7].toInt() xor 1).toByte() }))
            rejected(ElevationLoadException.Reason.GZIP) { BoundedTerrainBytes.inflate(encoded, 64) }
    }
    @Test fun maskPaddingIsRejectedByDecodedBoundary() {
        val mask = ByteArray(AnchorageTerrain.DECODED_MASK_BYTES).apply { this[lastIndex] = 2 }
        try {
            nz.bushline.shared.elevation.ElevationGrid(AnchorageTerrain.spec, AnchorageTerrain.provenance,
                ByteArray(AnchorageTerrain.DECODED_HEIGHT_BYTES), mask)
            fail("Nonzero padding accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
