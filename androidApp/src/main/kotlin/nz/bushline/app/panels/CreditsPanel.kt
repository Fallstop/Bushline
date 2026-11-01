package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.imagery.imageryPack
import nz.bushline.app.pack.PackState
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.format.Units

@Composable
fun ColumnScope.CreditsPanel(pack: PackState, onClose: () -> Unit, imagery: ImageryState = ImageryState.NotIncluded) {
    CardHead(
        eyebrow = "Sources & licences", title = "Map credits",
        trailing = { IconAction(Icons.Close, "Close credits", onClose) },
    )
    val manifest = (pack as? PackState.Ready)?.pack?.manifest
    manifest?.sources?.forEach { s ->
        Section(s.id.replace('-', ' '))
        Text(s.attribution, style = Type.label)
        listOfNotNull(s.licence, s.licenceUrl).joinToString(" · ").ifEmpty { null }?.let { Text(it, style = Type.mono) }
        s.changes?.let { Text("Changes: $it", style = Type.small) }
    }
    imageryPack(imagery)?.manifest?.let { m ->
        Section("Aerial imagery")
        Text(m.attribution, style = Type.label)
        Text("${m.licence} · ${m.sourceTitle}", style = Type.mono)
        Text("Changes: reprojected to Web Mercator, cropped to ${"%.1f".format(m.coverageAreaKm2)} km² around Anchorage, " +
            "lossy AVIF colour with lossless transparency. Photos may be out of date.", style = Type.small)
    }
    Section("Map labels")
    Text("Noto Sans glyphs © The Noto Project Authors, SIL Open Font License 1.1, via protomaps/basemaps-assets.", style = Type.body)
    Section("Renderer")
    Text("MapLibre Native for Android 13.7.1, BSD 2-Clause.", style = Type.body)
    Note(
        if (manifest == null) "No pack is loaded."
        else "Full licence texts ship with the pack (${Units.bytes(manifest.component("attribution")?.bytes ?: 0)}). " +
            "Data dates and processing are recorded in its provenance file.",
    )
}
