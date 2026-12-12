package nz.bushline.app.tileapi

import kotlinx.serialization.json.*
import nz.bushline.shared.tileapi.Tile
import java.io.IOException

/**
 * Eight compact country-scale vector tiles for the bundled map style. Draw these assets before
 * any release is available. Once a release is known, reuse them only for the same archive.
 * Keep the original NZ geometry and only the properties used by the renderer.
 * See tooling/maps/country_overview.py for the original data, extent and checksums.
 */
internal class CountryOverview(private val read: (String) -> ByteArray) {
    fun resolve(id: String, layer: String, tile: Tile, current: VerifiedRelease?): InstalledTile? {
        if (tile.z !in 3..5 || layer != "osm" || current?.release?.id != id) return null
        val overview = current.indices.firstOrNull { it.layer.id == layer }?.layer?.overview
        if (overview?.blob?.sha256 != ARCHIVE) return null
        if (tile.z == 3 && (tile.x != 7 || tile.y !in 4..5)) return null
        if (tile.z == 4 && (tile.x != 15 || tile.y !in 9..10)) return null
        if (tile.z == 5 && (tile.x !in 30..31 || tile.y !in 19..20)) return null
        return try {
            InstalledTile(read("overview/${tile.z}/${tile.x}/${tile.y}.pbf"), "mvt", "none")
        } catch (_: IOException) {
            null // Fall through to the usual installed area and network paths.
        }
    }

    companion object {
        const val ARCHIVE = "fd8930ce62776210b336e95ae210e6194d57112e00b304619f7b4f4bfe7ae251"
        const val HIDE_AT = 7

        fun source() = buildJsonObject {
            put("type", "vector")
            putJsonArray("tiles") { add("asset://overview/{z}/{x}/{y}.pbf") }
            put("minzoom", 3)
            put("maxzoom", 5)
            put("tileSize", 512)
            putJsonArray("bounds") { add(166.3); add(-47.4); add(178.7); add(-34.3) }
            put("attribution", "Protomaps basemap · © OpenStreetMap contributors · Natural Earth")
        }
    }
}
