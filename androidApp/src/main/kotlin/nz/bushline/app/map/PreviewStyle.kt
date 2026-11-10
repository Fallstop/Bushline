package nz.bushline.app.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nz.bushline.app.shell.Basemap
import nz.bushline.app.shell.Overlays

/** Discard invisible layers and their sources before the small snapshot's native style is built. */
internal fun previewStyle(style: String, basemap: Basemap, relief: Boolean): String {
    return previewStyle(Json.parseToJsonElement(style).jsonObject, basemap, relief)
}

/** Page-owned: a pan changes the camera, never the style. At most six variants of one release survive. */
internal class PreviewStyles {
    private var json: String? = null
    private var root: JsonObject? = null
    private val variants = mutableMapOf<Pair<Basemap, Boolean>, String>()

    fun get(style: String, basemap: Basemap, relief: Boolean): String {
        if (json != style) {
            root = Json.parseToJsonElement(style).jsonObject
            json = style
            variants.clear()
        }
        return variants.getOrPut(basemap to relief) { previewStyle(requireNotNull(root), basemap, relief) }
    }
}

private fun previewStyle(root: JsonObject, basemap: Basemap, relief: Boolean): String {
    val shown = (root.getValue("layers") as JsonArray).map { it.jsonObject }.filter { layer ->
        val id = (layer.getValue("id") as JsonPrimitive).content
        AlidadeStyle.isVisible(id, basemap, Overlays(hillshade = relief)) &&
            !id.startsWith("doc-") && !id.startsWith("position")
    }.map { layer ->
        val layout = ((layer["layout"] as? JsonObject).orEmpty()) + ("visibility" to JsonPrimitive("visible"))
        JsonObject(layer + ("layout" to JsonObject(layout)))
    }
    val used = shown.mapNotNull { (it["source"] as? JsonPrimitive)?.content }.toSet()
    val sources = root.getValue("sources").jsonObject.filterKeys { it in used }
    return JsonObject(root + mapOf("layers" to JsonArray(shown), "sources" to JsonObject(sources))).toString()
}
