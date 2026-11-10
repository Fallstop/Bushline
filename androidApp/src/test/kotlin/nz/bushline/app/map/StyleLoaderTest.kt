package nz.bushline.app.map

import kotlinx.coroutines.runBlocking
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StyleLoaderTest {
    private val template = File("src/main/assets/${AlidadeStyle.TEMPLATE_ASSET}").readText()
    private val origin = "https://tiles.example"
    private val file = File(Files.createTempDirectory("style").toFile(), "tile-api/style.json")
    private fun loader(stamp: String = "build-1", at: String = origin) = StyleLoader(file, at, { stamp }, { template })

    @Test fun theStyleOfAKnownReleaseIsKeptForTheNextLaunch() = runBlocking {
        assertNull("nothing kept before a release was seen", loader().stored())
        val built = loader().wired(TestRelease.NZ, 0, Basemap.Topo, Overlays(), 14.0).wired
        assertEquals(AlidadeStyle.build(template, TestRelease.NZ, origin), built)
        assertEquals(built, loader().stored())
    }

    @Test fun aReloadGenerationIsNotKept() = runBlocking {
        val plain = loader().wired(TestRelease.NZ, 0, Basemap.Topo, Overlays(), 14.0).wired
        loader().wired(TestRelease.NZ, 3, Basemap.Topo, Overlays(), 14.0)
        assertEquals(plain, loader().stored())
    }

    @Test fun anotherBuildOrOriginDoesNotUseIt() = runBlocking {
        loader().wired(TestRelease.NZ, 0, Basemap.Topo, Overlays(), 14.0).wired
        assertNull(loader(stamp = "build-2").stored())
        // Kept under the same stamp, but its tiles are not on this origin.
        assertNull(loader(at = "https://other.example").stored())
    }

    @Test fun aKeptStyleThatReachesOutsideTheReleaseIsIgnored() = runBlocking {
        val built = loader().wired(TestRelease.NZ, 0, Basemap.Topo, Overlays(), 14.0).wired
        file.writeText("build-1\n" + built.replace("asset://glyphs", "https://fonts.example/glyphs"))
        assertNull(loader().stored())
        file.writeText("build-1\nnot json")
        assertNull(loader().stored())
    }
}
