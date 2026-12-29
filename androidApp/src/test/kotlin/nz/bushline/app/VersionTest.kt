package nz.bushline.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

/** What the stores read beside the build: gradle.properties and the changelogs. */
class VersionTest {
    private val gradle = Properties().apply { File("../gradle.properties").inputStream().use(::load) }
    private fun of(key: String) = gradle.getProperty("bushline.$key")
    private val code = of("versionCode").toInt()

    @Test
    fun theVersionCodeIsWhatVersionAndBuildComeTo() =
        assertEquals((of("version").split(".") + of("build")).fold(0) { sum, part -> sum * 100 + part.toInt() }, code)

    @Test
    fun theVersionHasAChangelogThatFitsTheStores() {
        val text = File("../fastlane/metadata/android/en-US/changelogs/$code.txt").readText()
        assertTrue("${text.length} characters", text.isNotBlank() && text.length <= 500)
    }
}
