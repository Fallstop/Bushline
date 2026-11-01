package nz.bushline.app

import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import nz.bushline.app.download.DownloadState
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.pack.MapPackState
import nz.bushline.app.pack.MapSource
import nz.bushline.app.pack.PackOrigin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Catalogue → verified manifest → durable transfer with pause and Range resume → render → delete,
 * driven through the real Packs UI against a loopback server serving the staged fixture bytes.
 */
@RunWith(AndroidJUnit4::class)
class PackDownloadEndToEndTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val graph get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BushlineApplication).graph
    private lateinit var server: LoopbackPackServer

    @Before fun serve() {
        // 64 KiB per 25 ms keeps the 8.7 MB transfer slow enough to pause from the UI.
        server = LoopbackPackServer(InstrumentationRegistry.getInstrumentation().targetContext.assets, chunkDelayMillis = 25)
        graph.packs.useServerForTest(OriginHttpTransport(server.origin, allowLoopbackHttpForTests = true), listOf(server.manifest))
        cleanUp()
    }

    @After fun stop() {
        cleanUp()
        graph.packs.useServerForTest(null)
        server.close()
    }

    private fun cleanUp() {
        val lib = graph.packs.library.value
        lib.jobs.forEach { graph.packs.cancel(it.packId); runBlocking { graph.packs.discard(it.packId).join() } }
        if (lib.selection != MapSource.Bundled) graph.packs.select(MapSource.Bundled)
        lib.downloaded.forEach { runBlocking { graph.packs.delete(it.packId).join() } }
    }

    private fun waitFor(ms: Long = 30_000, what: String, p: () -> Boolean) = try { rule.waitUntil(ms) { p() } }
        catch (e: Throwable) { throw AssertionError("Timed out: $what. Library ${graph.packs.library.value}", e) }

    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun tapIcon(label: String) = rule.onNode(hasContentDescription(label, substring = true) and hasClickAction()).performScrollTo().performClick()
    private val vm get() = androidx.lifecycle.ViewModelProvider(rule.activity)[nz.bushline.app.shell.ShellViewModel::class.java]

    /** Offline maps through the Library, opened to full height so every row is on screen. */
    private fun openOffline() {
        rule.onNodeWithContentDescription("Library").performClick()
        tap("Offline maps")
        rule.runOnUiThread { vm.update { it.copy(detent = nz.bushline.app.shell.Detent.Full) } }
    }

    @Test fun downloadPauseResumeVerifyRenderAndDeleteThroughTheUi() {
        waitFor(what = "bundled map") { rule.onAllNodes(hasContentDescription("Scale ruler", substring = true), true).fetchSemanticsNodes().isNotEmpty() }
        openOffline()
        tap("Check for maps")
        waitFor(what = "catalogue") { rule.onAllNodes(hasContentDescription(", 8.7 MB", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText("same as the included map", substring = true).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        tapIcon(", 8.7 MB")
        tap("Download")

        waitFor(what = "durable progress past 15%") {
            rule.onAllNodes(hasContentDescription("% downloaded", substring = true)).fetchSemanticsNodes().any { n ->
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.first()?.substringBefore('%')?.toIntOrNull()?.let { it >= 15 } == true
            }
        }
        tapIcon("Pause download")
        waitFor(what = "paused job") { graph.packs.library.value.jobs.any { it.state == DownloadState.PAUSED && !it.live } }
        val paused = graph.packs.library.value.jobs.single()
        assertTrue("paused offset is durable and partial: ${paused.durableBytes}", paused.durableBytes in 1 until server.totalObjectBytes)
        tapIcon("Resume download")
        waitFor(60_000, "installed pack") { graph.packs.library.value.let { it.downloaded.isNotEmpty() && it.jobs.isEmpty() } }
        assertTrue("resume used a byte range: ${server.requests}", server.requests.any { it.contains("bytes=") })
        assertEquals(server.totalObjectBytes, graph.packs.library.value.usage!!.uniqueObjectBytes)

        tap("Show")
        waitFor(what = "downloaded map") { rule.onAllNodesWithContentDescription("Offline map: downloaded pack").fetchSemanticsNodes().isNotEmpty() }
        val handle = (graph.packs.map.value as MapPackState.Ready).handle
        assertTrue(handle.pack.origin is PackOrigin.Downloaded)
        assertTrue("map reads the download store, not the bundled copy", handle.pack.file("vector").path.contains("pack-store/objects"))
        rule.runOnUiThread { vm.update { it.home() } }
        waitFor(what = "camera on downloaded pack") { rule.onAllNodes(hasContentDescription("Scale ruler", substring = true), true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("renderer drew vector tiles from the downloaded pack", RenderProbe.renderedFeatureCount(rule.activity) > 0)

        openOffline()
        tapIcon("Delete ")
        tap("Delete 8.7 MB")
        waitFor(what = "fallback to included map") { rule.onAllNodesWithContentDescription("Offline map: included pack").fetchSemanticsNodes().isNotEmpty() }
        waitFor(what = "objects freed after map teardown") { graph.packs.library.value.usage?.uniqueObjectBytes == 0L }
        assertTrue(handle.isReleased)
        Log.i("PackE2E", "requests ${server.requests}")
    }
}
