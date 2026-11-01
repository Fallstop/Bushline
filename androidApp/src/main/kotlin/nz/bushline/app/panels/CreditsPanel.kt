package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.imagery.imageryPack
import nz.bushline.app.pack.PackState
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.theme.Type

@Composable
fun ColumnScope.CreditsPanel(pack: PackState, nav: PageNav, imagery: ImageryState = ImageryState.NotIncluded) {
    PeekArea { Header("Sources & licences", null, nav) }
    val manifest = (pack as? PackState.Ready)?.pack?.manifest
    manifest?.sources?.forEach { s ->
        Credit(s.id.replace('-', ' '), s.attribution, listOfNotNull(s.licence, s.licenceUrl).joinToString(" · "), s.changes?.let { "Changes: $it" })
    }
    imageryPack(imagery)?.manifest?.let { m ->
        Credit("Aerial imagery", m.attribution, "${m.licence} · ${m.sourceTitle}",
            "Changes: reprojected, cropped to ${"%.1f".format(m.coverageAreaKm2)} km², lossy AVIF colour. Photos may be out of date.")
    }
    Credit("Map labels", "Noto Sans © The Noto Project Authors", "SIL Open Font License 1.1", null)
    Credit("Renderer", "MapLibre Native for Android 13.7.1", "BSD 2-Clause", null)
    if (manifest == null) Note("No map is loaded.")
}

@Composable
private fun Credit(title: String, who: String, licence: String, changes: String?) {
    Section(title)
    Text(who, style = Type.label)
    if (licence.isNotEmpty()) Text(licence, style = Type.mono)
    changes?.let { Text(it, style = Type.small, modifier = Modifier.padding(top = 2.dp)) }
}
