package nz.bushline.app

import nz.bushline.app.pack.FixtureInstaller
import nz.bushline.shared.pack.PackComponent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class FixtureInstallerTest {
    private val data = "Anchorage offline fixture bytes".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val dir = Files.createTempDirectory("pack").toFile()
    private fun component(bytes: Long = data.size.toLong(), hash: String = sha) =
        PackComponent(id = "vector", localPath = "x/$hash.pmtiles", bytes = bytes, sha256 = hash, format = "pmtiles")

    @Test fun verifiedCopyLandsAtomically() {
        val target = File(dir, component().fileName)
        FixtureInstaller.copyVerified(data.inputStream(), component(), target)
        assertTrue(target.readBytes().contentEquals(data))
        assertFalse(File(dir, "${target.name}.part").exists())
    }

    @Test fun hashMismatchLeavesNothingBehind() {
        val bad = component(hash = "0".repeat(64))
        val target = File(dir, bad.fileName)
        assertThrows(IllegalStateException::class.java) { FixtureInstaller.copyVerified(data.inputStream(), bad, target) }
        assertFalse(target.exists())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun truncatedInputIsRejected() {
        val c = component(bytes = data.size + 1L)
        assertThrows(IllegalStateException::class.java) { FixtureInstaller.copyVerified(data.inputStream(), c, File(dir, c.fileName)) }
    }
}
