package nz.bushline.app.pack

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nz.bushline.shared.geo.LatLon

/** A GeoJSON polygon: the first ring is the outline, later rings are holes. Rings are [lon, lat] pairs. */
data class CoveragePolygon(val rings: List<List<DoubleArray>>) {
    fun contains(p: LatLon): Boolean = rings.isNotEmpty() && inside(rings[0], p) && rings.drop(1).none { inside(it, p) }

    private fun inside(ring: List<DoubleArray>, p: LatLon): Boolean {
        var hit = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val (xi, yi) = ring[i].let { it[0] to it[1] }
            val (xj, yj) = ring[j].let { it[0] to it[1] }
            if ((yi > p.lat) != (yj > p.lat) && p.lon < (xj - xi) * (p.lat - yi) / (yj - yi) + xi) hit = !hit
            j = i
        }
        return hit
    }
}

/**
 * Where each component's data is actually valid, read from the publisher's `coverage.validCoverage`
 * geometry. The bbox is only a search window: a component without a polygon has unknown coverage,
 * and is never drawn as fully covered.
 */
class PackCoverage(private val byComponent: Map<String, List<CoveragePolygon>>) {
    fun polygons(componentId: String): List<CoveragePolygon> = byComponent[componentId].orEmpty()

    fun isKnown(componentId: String) = polygons(componentId).isNotEmpty()

    /** Null when the component has no coverage geometry, so callers can say "unknown" instead of "outside". */
    fun contains(componentId: String, p: LatLon): Boolean? =
        polygons(componentId).takeIf { it.isNotEmpty() }?.any { it.contains(p) }

    /**
     * A world polygon dimming everything outside [componentId]'s coverage, plus its edge lines.
     * Holes inside the coverage are dimmed too. Unknown coverage dims the whole map.
     */
    fun maskGeoJson(componentId: String): String {
        val polys = polygons(componentId)
        val world = "[[-180,-85],[180,-85],[180,85],[-180,85],[-180,-85]]"
        val outerHoles = polys.joinToString("") { ",${ring(it.rings[0])}" }
        val features = mutableListOf(feature("outside", "Polygon", "[$world$outerHoles]"))
        polys.flatMap { it.rings.drop(1) }.forEach { features += feature("outside", "Polygon", "[${ring(it)}]") }
        polys.flatMap { it.rings }.forEach { features += feature("edge", "LineString", ring(it)) }
        return """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""
    }

    /** Outline-only features for previewing where a pack would cover, without a dimming mask. */
    fun outlineFeatures(componentId: String, packId: String): List<String> = polygons(componentId).flatMap { it.rings }.map {
        """{"type":"Feature","properties":{"packId":${JsonPrimitive(packId)}},""" +
            """"geometry":{"type":"LineString","coordinates":${ring(it)}}}"""
    }

    companion object {
        val EMPTY = PackCoverage(emptyMap())
        private val json = Json { ignoreUnknownKeys = true }

        /** [sourceManifestJson] is the complete fixture manifest; unknown or malformed coverage is skipped. */
        fun parse(sourceManifestJson: String): PackCoverage = runCatching {
            val root = json.parseToJsonElement(sourceManifestJson).jsonObject
            val out = mutableMapOf<String, List<CoveragePolygon>>()
            root["components"]?.jsonArray?.forEach { el ->
                val c = el.jsonObject
                val id = c["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val geometry = (c["coverage"] as? JsonObject)?.get("validCoverage") as? JsonObject ?: return@forEach
                runCatching { polygonsOf(geometry) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { out[id] = it }
            }
            PackCoverage(out)
        }.getOrDefault(EMPTY)

        private fun polygonsOf(g: JsonObject): List<CoveragePolygon> {
            val coords = g["coordinates"]!!.jsonArray
            return when (g["type"]?.jsonPrimitive?.contentOrNull) {
                "Polygon" -> listOf(polygon(coords))
                "MultiPolygon" -> coords.map { polygon(it.jsonArray) }
                else -> emptyList()
            }
        }

        private fun polygon(rings: JsonArray): CoveragePolygon = CoveragePolygon(rings.map { r ->
            r.jsonArray.map { pt ->
                val a = pt.jsonArray
                val lon = a[0].jsonPrimitive.double
                val lat = a[1].jsonPrimitive.double
                require(lon in -180.0..180.0 && lat in -90.0..90.0)
                doubleArrayOf(lon, lat)
            }.also { require(it.size >= 4) }
        }.also { require(it.isNotEmpty()) })

        private fun ring(r: List<DoubleArray>) = r.joinToString(",", "[", "]") { "[${it[0]},${it[1]}]" }

        private fun feature(role: String, type: String, coordinates: String) =
            """{"type":"Feature","properties":{"role":"$role"},"geometry":{"type":"$type","coordinates":$coordinates}}"""
    }
}
