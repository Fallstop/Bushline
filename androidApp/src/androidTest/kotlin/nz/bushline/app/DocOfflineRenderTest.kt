package nz.bushline.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.emptyFlow
import nz.bushline.app.doc.DocSnapshot
import nz.bushline.app.map.MapHost
import nz.bushline.app.map.MapInsets
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.CameraReadout
import nz.bushline.app.shell.Overlays
import nz.bushline.shared.doc.DocFeatures
import nz.bushline.shared.geo.LatLon
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import java.io.File

/** DOC data stored on the phone draws on the real map with no release and no network. */
@RunWith(AndroidJUnit4::class)
class DocOfflineRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @JvmStatic @BeforeClass fun offline() = MapLibre.setConnected(false)
        @JvmStatic @AfterClass fun restore() = MapLibre.setConnected(null)
    }

    @Test fun storedDocDrawsWithoutAReleaseOrNetwork() {
        val dir = File(rule.activity.cacheDir, "doc-offline-${System.nanoTime()}").apply { mkdirs() }
        val tracks = File(dir, "tracks.geojson").apply { writeText(
            """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:T1","geometry":{"type":"LineString","coordinates":[[173.04,-40.96],[173.06,-40.96]]},"properties":{"assetId":"T1","name":"Offline track","characteristics":{"USER_STATUS":["OPEN"]},"quality":{},"clipped":false}}]}""") }
        val huts = File(dir, "huts.geojson").apply { writeText(
            """{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H1","geometry":{"type":"Point","coordinates":[173.05,-40.961]},"properties":{"assetId":"H1","name":"Offline hut","characteristics":{"WEB_HUT_BUNKS":["6"]},"rawProperties":{"SubObjectType":"Standard Hut"}}}]}""") }
        val doc = DocSnapshot(DocFeatures.parseTracks(tracks.readText()), DocFeatures.parseHuts(huts.readText()), emptyList(),
            tracks, huts, null, "offline-test", "2026-11-03", "DOC")
        rule.setContent {
            MapHost(release = null, releaseKnown = true, doc = doc, basemap = Basemap.Topo, overlays = Overlays(), selectedTrackAssetId = null,
                insets = MapInsets(), commands = emptyFlow(), onCamera = { _, _ -> }, onTap = {}, modifier = Modifier.fillMaxSize(),
                initialCamera = CameraReadout(LatLon(-40.96, 173.05), 14.0, 0.0, 0.0))
        }
        rule.waitUntil(30_000) { RenderProbe.find(rule.activity.window.decorView) != null }
        // Polled inside waitUntil, which also advances the test's frame clock: MapHost applies DOC files in an effect.
        var drawn = 0
        runCatching { rule.waitUntil(30_000) { drawn = RenderProbe.renderedFeatureCount(rule.activity, timeoutMs = 200, layers = arrayOf("doc-track", "doc-hut")); drawn > 0 } }
        assertTrue("no DOC features drawn from the stored files", drawn > 0)
        dir.deleteRecursively()
    }
}
