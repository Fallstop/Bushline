package nz.bushline.app.share

import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GpxFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val files get() = GpxFiles(temp.root)

    @Test fun namesStayReadableAndOverlappingExportsAreIndependent() {
        val first = files.write("../../Tūī <Camp>") { it.append("first") }
        val second = files.write("Tūī Camp") { it.append("second") }
        assertEquals("Tūī Camp.gpx", first.name)
        assertEquals(temp.root, first.parentFile!!.parentFile)
        assertNotEquals(first, second)
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
        assertEquals("Bushline.gpx", files.write("../..") {}.name)
        first.parentFile!!.setLastModified(1)
        files.write("Later") {}
        assertFalse(first.exists())
        assertTrue(second.exists())
    }

    @Test fun failedWritesNeverLeaveHalfAnExport() {
        assertThrows(IOException::class.java) {
            files.write("No space") { it.append("partial"); throw IOException() }
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }
}
