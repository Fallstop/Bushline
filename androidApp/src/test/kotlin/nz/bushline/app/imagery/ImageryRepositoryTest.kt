package nz.bushline.app.imagery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

class ImageryRepositoryTest {
    private val dir = Files.createTempDirectory("imagery").toFile()
    private val probe = byteArrayOf(0x41, 0x56, 0x49, 0x46)
    private val alpha = byteArrayOf(0, -1, -1, 0)
    private val archive = ImageryFixtures.archive(listOf(Triple(0, 0L, 0L), Triple(1, 0L, 0L)), listOf(byteArrayOf(5), probe))
    private val manifest = ImageryFixtures.manifest(archive, probe, alpha)
    private val sha = ImageryFixtures.sha(archive)

    private fun repo(
        assets: Map<String, ByteArray> = mapOf("imagery/manifest.json" to manifest.toByteArray(), "imagery/$sha.pmtiles" to archive),
        tested: Set<String> = setOf(sha),
        decode: (ByteArray) -> DecodedAlpha? = { DecodedAlpha(2, 2, alpha) },
    ) = ImageryRepository(MainScope(), Dispatchers.Unconfined, dir, { p -> ByteArrayInputStream(assets[p] ?: throw FileNotFoundException(p)) }, decode, tested)

    @Test fun buildWithoutImageryIsReportedAsNotIncluded() {
        assertEquals(ImageryState.NotIncluded, repo(assets = emptyMap()).install())
    }

    @Test fun readyAfterVerifiedCopyAndProbeAndStaleRevisionsAreRemoved() {
        File(dir, "old.pmtiles").writeBytes(byteArrayOf(1))
        File(dir, "old.pmtiles.verified").writeText("x")
        var probed: ByteArray? = null
        val s = repo(decode = { probed = it; DecodedAlpha(2, 2, alpha) }).install()
        assertTrue("$s", s is ImageryState.Ready)
        val pack = (s as ImageryState.Ready).pack
        assertTrue(pack.file.readBytes().contentEquals(archive))
        assertTrue("the probe must be the manifest's named tile", probed!!.contentEquals(probe))
        assertEquals(setOf("$sha.pmtiles", "$sha.pmtiles.verified"), dir.list()!!.toSet())
        assertEquals(0.25, pack.manifest.sourceResolutionMetres, 0.0)
    }

    /** A platform decoder that returns null for AVIF would make MapLibre draw nothing. */
    @Test fun unsupportedWhenThePlatformCannotDecodeAvif() {
        val s = repo(decode = { null }).install()
        assertTrue("$s", s is ImageryState.Unsupported)
        assertTrue((s as ImageryState.Unsupported).reason.contains("cannot read AVIF"))
    }

    @Test fun unsupportedWhenTransparencyIsLostOrSizeDiffers() {
        val opaque = repo(decode = { DecodedAlpha(2, 2, byteArrayOf(-1, -1, -1, -1)) }).install()
        assertTrue((opaque as ImageryState.Unsupported).reason.contains("without exact transparency (4 of 2"))
        val small = repo(decode = { DecodedAlpha(1, 1, byteArrayOf(-1)) }).install()
        assertTrue((small as ImageryState.Unsupported).reason.contains("1×1"))
    }

    @Test fun corruptObjectFailsAndLeavesNothingInPlace() {
        val bad = archive.copyOf().also { it[it.size - 1] = 9 }
        val s = repo(assets = mapOf("imagery/manifest.json" to manifest.toByteArray(), "imagery/$sha.pmtiles" to bad)).install()
        assertTrue("$s", s is ImageryState.Failed)
        assertFalse(File(dir, "$sha.pmtiles").exists())
        assertFalse(File(dir, "$sha.pmtiles.part").exists())
    }

    @Test fun untestedImageryIsNotDrawn() {
        val s = repo(tested = emptySet()).install()
        assertEquals(ImageryState.Failed("this imagery has not been tested with this version of Bushline"), s)
    }

    @Test fun archiveHeaderMustAgreeWithManifest() {
        val png = ImageryFixtures.archive(listOf(Triple(0, 0L, 0L), Triple(1, 0L, 0L)), listOf(byteArrayOf(5), probe), tileType = 2)
        val m = ImageryFixtures.manifest(png, probe, alpha)
        val sha2 = ImageryFixtures.sha(png)
        val s = repo(assets = mapOf("imagery/manifest.json" to m.toByteArray(), "imagery/$sha2.pmtiles" to png), tested = setOf(sha2)).install()
        assertEquals(ImageryState.Failed("the archive header does not declare AVIF tiles"), s)
    }
}
