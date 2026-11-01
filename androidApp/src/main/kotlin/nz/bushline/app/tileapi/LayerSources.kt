package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.shared.tileapi.Layer
import org.maplibre.android.style.sources.*

object LayerSources {
    fun wireStyle(style: String, release: VerifiedRelease, origin: String): String {
        val root = Json.parseToJsonElement(style).let { it as JsonObject }
        val sources = (root.getValue("sources") as JsonObject).toMutableMap()
        for (index in release.indices) {
            val layer = index.layer
            val sourceId = when (layer.id) { "osm" -> "vector"; "topo50" -> "topo"; "aerial" -> "imagery"; "satellite" -> "satellite"; else -> continue }
            if (layer.kind == "vector") {
                val schema = layer.original["bushline"] as JsonObject
                val binding = schema["schema"] as JsonObject
                if (binding["name"].toString() != "\"protomaps-basemap\"" || binding["version"].toString() != "\"4.15.2\"") continue
            }
            sources[sourceId] = buildJsonObject {
                put("type", JsonPrimitive(layer.kind))
                put("tiles", JsonArray(layer.tiles.map { JsonPrimitive(origin + it) }))
                put("minzoom", JsonPrimitive(layer.minZoom))
                put("maxzoom", JsonPrimitive(layer.maxZoom))
                put("tileSize", JsonPrimitive(layer.tileSize))
                put("bounds", JsonArray(listOf(layer.bounds.west, layer.bounds.south, layer.bounds.east, layer.bounds.north).map { JsonPrimitive(it) }))
                put("attribution", JsonPrimitive(layer.attribution))
            }
        }
        val layers = (root.getValue("layers") as JsonArray).toMutableList()
        fun at(id: String) = layers.indexOfFirst { (it as JsonObject)["id"].toString() == "\"$id\"" }
        if ("imagery" in sources) {
            val aerial = Json.parseToJsonElement("""{"id":"imagery-raster","type":"raster","source":"imagery","paint":{"raster-fade-duration":0}}""")
            val below = at("topo-raster")
            layers.add(if (below < 0) layers.size else below, aerial)
        }
        if ("satellite" in sources) {
            // Directly beneath aerial (the imagery- prefix shares its visibility), so aerial gaps show the national base.
            val satellite = Json.parseToJsonElement("""{"id":"imagery-satellite-raster","type":"raster","source":"satellite","paint":{"raster-fade-duration":0}}""")
            val below = at("imagery-raster").takeIf { it >= 0 } ?: at("topo-raster")
            layers.add(if (below < 0) layers.size else below, satellite)
        }
        return JsonObject(root + mapOf("sources" to JsonObject(sources), "layers" to JsonArray(layers))).toString()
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
