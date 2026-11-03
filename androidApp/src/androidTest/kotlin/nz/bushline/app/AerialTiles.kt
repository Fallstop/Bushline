package nz.bushline.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import nz.bushline.app.download.DownloadStore
import nz.bushline.app.download.OriginHttpTransport
import nz.bushline.app.tileapi.*
import nz.bushline.shared.tileapi.AreaPlanner
import nz.bushline.shared.tileapi.Bounds
import nz.bushline.shared.tileapi.Tile
import org.junit.Assert.assertEquals
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/** The six published aerial z18 tiles in androidTest assets/aerial (provenance in its README). */
object AerialTiles {
    /** The Otago survey's corner: transparent where x ≥ 222–229 and y ≥ 359–371. */
    val CORNER = Tile(18, 254468, 169511)
    val SEA = listOf(Tile(18, 254467, 169510), Tile(18, 254468, 169510), Tile(18, 254467, 169511), CORNER)
    /** Bark Bay, Abel Tasman: bush, a hut roof, sand and estuary. */
    val LAND = listOf(Tile(18, 257082, 163778), Tile(18, 257083, 163778))
    val ALL = SEA + LAND
    /** The style background the imagery is drawn over, so uncovered pixels are unmistakable. */
    val BACKGROUND = listOf(0xff, 0x00, 0xff)

    fun bytes(t: Tile): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("aerial/${t.z}-${t.x}-${t.y}.avif").use { it.readBytes() }

    /** The call MapLibre 13.7.1 makes for raster tiles: BitmapFactory with default options. */
    fun decode(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("BitmapFactory returned null")

    /** Latitude and longitude of a position in tile pixels; texel (x, y) has its centre at x + 0.5, y + 0.5. */
    fun latLon(t: Tile, px: Double, py: Double): Pair<Double, Double> {
        val n = (1 shl t.z).toDouble()
        val wx = (t.x + px / 512) / n
        val wy = (t.y + py / 512) / n
        return atan(sinh(PI * (1 - 2 * wy))) * 180 / PI to wx * 360 - 180
    }
}

/**
 * The fixture tiles as production gets them: a release from a loopback server, installed as an offline
 * area, answered by the app's installed-first tile client with no network, and drawn by the app's own
 * `imagery-raster` layer on the `imagery` source that LayerSources wires from the release.
 */
class AerialArea(activity: Activity) : AutoCloseable {
    val fake = TileApiFixture(AerialTiles.ALL.associateWith(AerialTiles::bytes), layer = "aerial",
        attribution = "LINZ aerial surveys (Otago, Tasman); CC BY 4.0; test fixture", cellZoom = 12)
    private val root = File(activity.cacheDir, "aerial-proof-${System.nanoTime()}").apply { mkdirs() }
    private val transport = OriginHttpTransport(fake.origin, true)
    private val metadata = MetadataClient(transport, File(root, "metadata"))
    val release = metadata.refresh()
    private val store = DownloadStore(File(root, "areas"), transport, safetyReserveBytes = 0)
    private val areas = AreaStore(store, metadata)
    /** Requests the server had seen once the area was installed; nothing after that may reach it. */
    val requestsAfterInstall: Int
    /** Tiles answered from the installed area with data, not as empty. */
    val served = AtomicInteger()
    private val client = tileHttpClient(File(root, "cache"), fake.origin,
        InstalledTiles { r, l, t -> areas.resolve(r, l, t)?.also { if (it.bytes != null) served.incrementAndGet() } }, { false })
    private val graph = (activity.application as BushlineApplication).graph

    init {
        val plan = AreaPlanner.plan(release.indices, AreaPlanner.bounds(Bounds(168.0, -48.0, 174.0, -40.0)), 18..18)
        check(plan.objects.size == 2) { "the plan should hold both fixture cells: ${plan.objects}" }
        areas.install("aerial-test", "r1", plan, release)
        requestsAfterInstall = fake.requests.size
    }

    /** Points [map] at the installed area with the wired style, offline. */
    fun attach(map: MapLibreMap, style: String = wiredStyle()) {
        MapLibre.setConnected(true)
        HttpRequestUtil.setOkHttpClient(client)
        ImageryProbe.onMain { map.setMaxZoomPreference(20.0); map.setStyle(Style.Builder().fromJson(style)) }
    }

    fun wiredStyle(): String {
        val bundled = InstrumentationRegistry.getInstrumentation().targetContext.assets.open("style/alidade.json").bufferedReader().use { it.readText() }
        val layer = Json.parseToJsonElement(bundled).jsonObject.getValue("layers").jsonArray
            .single { it.jsonObject["id"]?.jsonPrimitive?.content == "imagery-raster" }
        val base = """{"version":8,"sources":{"imagery":{"type":"raster","tiles":[],"tileSize":256}},"layers":[""" +
            """{"id":"background","type":"background","paint":{"background-color":"#ff00ff"}},$layer]}"""
        val wired = LayerSources.wireStyle(base, release, fake.origin)
        val imagery = Json.parseToJsonElement(wired).jsonObject.getValue("sources").jsonObject.getValue("imagery").jsonObject
        assertEquals(512, imagery.getValue("tileSize").jsonPrimitive.int)
        assertEquals("${fake.origin}/v1/r/device-r1/t/aerial/{z}/{x}/{y}", imagery.getValue("tiles").jsonArray.single().jsonPrimitive.content)
        return wired
    }

    override fun close() {
        graph.tiles.startHttpForTest()
        MapLibre.setConnected(null)
        client.cache!!.close(); areas.close(); store.close(); fake.close()
        root.deleteRecursively()
    }
}
