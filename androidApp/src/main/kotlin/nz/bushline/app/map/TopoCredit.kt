package nz.bushline.app.map

import nz.bushline.app.topo.TopoNative
import nz.bushline.app.topo.TopoPacks
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A vector Topo pack on this phone, as the credits describe it. */
data class TopoEdition(val scale: Scale, val built: String?) {
    enum class Scale(val title: String, val ratio: String) { Topo50("NZ Topo50", "1:50,000"), Topo250("NZ Topo250", "1:250,000") }

    /** The day Bushline drew the pack, in New Zealand, from its pointer's RFC 3339 build time. */
    val drawn: String? get() = built?.let { b ->
        val f = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        runCatching { f.format(OffsetDateTime.parse(b).atZoneSameInstant(ZoneId.of("Pacific/Auckland"))) }.getOrNull()
    }
}

/**
 * Who made the vector Topo basemap. It is not in the tile release, so its credit is written here rather than
 * read from release metadata; the build date comes from each pack's pointer.
 */
object TopoCredit {
    const val LICENSOR = "Toitū Te Whenua Land Information New Zealand"
    const val LICENCE = "CC BY 4.0"
    const val LICENCE_URL = "https://creativecommons.org/licenses/by/4.0/"
    const val CHANGES = "Drawn by Bushline from LINZ vector data and relief shading, in the style of the printed maps. Not an official LINZ map."

    fun editions(packs: List<TopoPacks.Pack>): List<TopoEdition> = packs.mapNotNull { p ->
        when (p.slot) {
            TopoNative.MAIN -> TopoEdition(TopoEdition.Scale.Topo50, p.pointer.built)
            TopoNative.OVERVIEW -> TopoEdition(TopoEdition.Scale.Topo250, p.pointer.built)
            else -> null
        }
    }

    /** The map only draws Topo with a Topo50 pack; Topo250 alone draws nothing. */
    fun drawn(editions: List<TopoEdition>) = editions.any { it.scale == TopoEdition.Scale.Topo50 }
}
