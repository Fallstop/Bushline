package nz.bushline.app.map

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.shared.tileapi.Layer

/**
 * Hillshade from the release's `elevation` layer. MapLibre reads alpha-0 no-data as 0 m, so a tile
 * holding both heights and no-data draws a false cliff. Only overview tiles (below the cell zoom) can
 * mix the two in one tile; cell tiles lie wholly inside or outside a cell. The overview therefore gets
 * its own source, used only below the cell zoom, so a missing cell tile never falls back to a parent
 * overview tile and its cliff.
 */
object ReliefStyle {
    const val SOURCE = "dem"
    const val OVERVIEW = "dem-overview"

    fun split(sources: MutableMap<String, JsonElement>, layers: List<JsonElement>, dem: Layer?): List<JsonElement> {
        val cells = sources[SOURCE] as? JsonObject ?: return layers
        dem ?: return layers
        val overview = dem.overview?.takeIf { dem.cellZoom > dem.minZoom }
        sources[SOURCE] = JsonObject(cells + ("minzoom" to JsonPrimitive(dem.cellZoom)))
        if (overview != null) sources[OVERVIEW] = JsonObject(cells - "attribution" + mapOf(
            "minzoom" to JsonPrimitive(dem.minZoom), "maxzoom" to JsonPrimitive(minOf(overview.maxZoom, dem.cellZoom - 1))))
        return layers.flatMap { l ->
            val o = l.jsonObject
            if ((o["source"] as? JsonPrimitive)?.content != SOURCE) return@flatMap listOf(l)
            val near = JsonObject(o + ("minzoom" to JsonPrimitive(dem.cellZoom)))
            if (overview == null) return@flatMap listOf(near)
            val far = JsonObject(o + mapOf("id" to JsonPrimitive(o.getValue("id").jsonPrimitive.content + "-overview"),
                "source" to JsonPrimitive(OVERVIEW), "maxzoom" to JsonPrimitive(dem.cellZoom)))
            listOf(far, near)
        }
    }
}
