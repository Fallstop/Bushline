package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.app.BuildConfig
import nz.bushline.app.map.ReliefStyle
import nz.bushline.shared.elevation.DemEncoding
import nz.bushline.shared.tileapi.Layer
import org.maplibre.android.style.sources.*

object LayerSources {
    /**
     * Style source IDs for the release layers the Alidade style knows how to draw. Topo is not one of them:
     * it is drawn from vector packs by its own layer (nz.bushline.app.topo), not from release tiles.
     */
    val SOURCE_FOR_LAYER = mapOf("osm" to "vector", "aerial" to "imagery", "satellite" to "satellite", "elevation" to ReliefStyle.SOURCE)
    private const val SCHEMA = "protomaps-basemap"
    private const val SCHEMA_VERSION = "4.15.2"

    /**
     * Binds the release's layers to the style's sources and drops every layer whose source the
     * release does not serve, so a partial release draws what it has instead of failing to load.
     */
    fun wireStyle(style: String, release: VerifiedRelease?, origin: String, generation: Int = 0): String {
        val root = Json.parseToJsonElement(style).jsonObject
        val sources = (root.getValue("sources") as JsonObject).toMutableMap<String, JsonElement>()
        if (release == null) sources["vector"] = CountryOverview.source()
        var dem: Layer? = null
        release?.indices?.forEach { index ->
            val layer = index.layer
            val sourceId = SOURCE_FOR_LAYER[layer.id] ?: return@forEach
            if (layer.kind == "vector" && !drawable(layer)) return@forEach
            val encoding = DemEncoding.of(layer)
            if (sourceId == ReliefStyle.SOURCE) { if (encoding?.drawableByMapLibre != true) return@forEach else dem = layer }
            sources[sourceId] = sourceJson(layer, origin, encoding != null, generation)
        }
        // Same aerial tiles capped one zoom lower: where a z18 tile is transparent (the top survey there is
        // coarser than 0.25 m), MapLibre stretches the z17 tile beneath it instead of showing satellite.
        val aerial = sources["imagery"] as? JsonObject
        val aerialMax = aerial?.get("maxzoom")?.jsonPrimitive?.int
        if (aerial != null && aerialMax != null && aerialMax > aerial.getValue("minzoom").jsonPrimitive.int) {
            sources["imagery-fallback"] = JsonObject(aerial - "attribution" + ("maxzoom" to JsonPrimitive(aerialMax - 1)))
        }
        val layers = (root.getValue("layers") as JsonArray).filter { l ->
            val source = (l.jsonObject["source"] as? JsonPrimitive)?.content
            if (source == "vector" && release == null) {
                (l.jsonObject["minzoom"]?.jsonPrimitive?.double ?: 0.0) < CountryOverview.HIDE_AT
            } else source == null || source in sources
        }.map { layer ->
            val o = layer.jsonObject
            val source = o["source"]?.jsonPrimitive?.content
            if (release == null && o["type"]?.jsonPrimitive?.content == "background") {
                // Above the last overview layer, paper means unknown. Blue would imply open water.
                val paint = o.getValue("paint").jsonObject
                val color = buildJsonArray {
                    add("step")
                    addJsonArray { add("zoom") }
                    add(paint.getValue("background-color"))
                    add(CountryOverview.HIDE_AT)
                    add("#e8e5e1")
                }
                JsonObject(o + ("paint" to JsonObject(paint + ("background-color" to color))))
            } else if (release == null && source == "vector") {
                val max = minOf(o["maxzoom"]?.jsonPrimitive?.double ?: 24.0, CountryOverview.HIDE_AT.toDouble())
                JsonObject(o + ("maxzoom" to JsonPrimitive(max)))
            } else if (source != "imagery-fallback" || aerialMax == null) layer
            else {
                // Raster cover rounds zoom + log2(512/tileSize). Before the finest level the two
                // pyramids decode identical tiles; keep the source's lower minzoom for its z17 underlay.
                val size = aerial.getValue("tileSize").jsonPrimitive.int
                val finest = (aerialMax - 0.5 - kotlin.math.log2(512.0 / size)).coerceAtLeast(0.0)
                JsonObject(o + ("minzoom" to JsonPrimitive(finest)))
            }
        }.let { ReliefStyle.split(sources, it, dem) }
        return JsonObject(root + mapOf("sources" to JsonObject(sources), "layers" to JsonArray(layers))).toString()
    }

    /** The style's paint is written for one vector schema; another would draw wrongly or not at all. */
    fun drawable(layer: Layer): Boolean {
        if (layer.kind != "vector") return true
        val schema = (layer.original["bushline"] as? JsonObject)?.get("schema") as? JsonObject ?: return false
        return (schema["name"] as? JsonPrimitive)?.content == SCHEMA && (schema["version"] as? JsonPrimitive)?.content == SCHEMA_VERSION
    }

    /**
     * [generation] > 0 adds a URL fragment, so MapLibre sees new tiles: re-setting an identical source would
     * keep its loaded tiles, including the empty ones answered while offline. TileInterceptor strips the
     * fragment, so the route and OkHttp's cache key are unchanged. The split DEM sources copy these tiles.
     * MapLibre caches the full URL. Separate native masks from the Java compatibility
     * fill so a raw tile cached by this build cannot draw a cliff in the stock SDK.
     */
    private fun sourceJson(layer: Layer, origin: String, dem: Boolean, generation: Int) = buildJsonObject {
        put("type", JsonPrimitive(if (dem) "raster-dem" else layer.kind))
        if (dem) put("encoding", JsonPrimitive("mapbox"))
        val mask = if (BuildConfig.NATIVE_AVIF) "mask" else "fill"
        val fragment = listOfNotNull(mask.takeIf { dem }, generation.takeIf { it > 0 }?.toString()).joinToString("-")
        put("tiles", JsonArray(layer.tiles.map { JsonPrimitive(origin + it + if (fragment.isEmpty()) "" else "#$fragment") }))
        put("minzoom", JsonPrimitive(layer.minZoom))
        put("maxzoom", JsonPrimitive(layer.maxZoom))
        put("tileSize", JsonPrimitive(layer.tileSize))
        put("bounds", JsonArray(listOf(layer.bounds.west, layer.bounds.south, layer.bounds.east, layer.bounds.north).map { JsonPrimitive(it) }))
        put("attribution", JsonPrimitive(layer.attribution))
    }

    fun tileSet(layer: Layer, origin: String): TileSet = TileSet("3.0.0", *layer.tiles.map { origin + it }.toTypedArray()).apply {
        name = layer.name
        minZoom = layer.minZoom.toFloat(); maxZoom = layer.maxZoom.toFloat()
        attribution = layer.attribution
        setBounds(layer.bounds.west.toFloat(), layer.bounds.south.toFloat(), layer.bounds.east.toFloat(), layer.bounds.north.toFloat())
    }
    fun source(layer: Layer, origin: String, sourceId: String = layer.id): Source =
        if (layer.kind == "vector") VectorSource(sourceId, tileSet(layer, origin))
        else RasterSource(sourceId, tileSet(layer, origin), layer.tileSize)
}
