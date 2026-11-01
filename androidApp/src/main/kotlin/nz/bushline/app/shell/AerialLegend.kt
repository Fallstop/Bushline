package nz.bushline.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import nz.bushline.app.imagery.ImageryManifest
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.imagery.imageryPack
import nz.bushline.app.panels.Eyebrow
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Type
import nz.bushline.shared.geo.BoundingBox

/** Wording for the aerial imagery layer, kept apart so every state reads the same everywhere. */
object AerialText {
    fun card(s: ImageryState) = when (s) {
        is ImageryState.Ready -> "LINZ 2024–25 · 0.25 m"
        ImageryState.Preparing -> "Checking…"
        ImageryState.NotIncluded -> "Not in this build"
        is ImageryState.Unsupported -> "Can't decode here"
        is ImageryState.Failed -> "Failed its check"
    }

    fun status(s: ImageryState) = when (s) {
        is ImageryState.Ready -> "Ready offline · this device's AVIF decoder passed the transparency check"
        ImageryState.Preparing -> "Verifying the aerial imagery…"
        ImageryState.NotIncluded -> "Aerial imagery isn't included in this build."
        is ImageryState.Unsupported -> "This device can't show it: ${s.reason}. Topo50 and OSM vector are unaffected."
        is ImageryState.Failed -> "Not shown: the imagery failed verification (${s.reason})."
    }

    fun facts(m: ImageryManifest) = listOf(
        "Photos taken ${m.captureNz}",
        "Source ${fmt(m.sourceResolutionMetres)} m · drawn at ${fmt(m.maxZoomGroundMetresPerPx)} m/px, no added detail",
        "Covers ${"%.1f".format(m.coverageAreaKm2)} km² around Anchorage only",
    )

    private fun fmt(v: Double) = "%.2f".format(v)
}

/**
 * The aerial layer's marginalia, in the spirit of a topo sheet's legend: when the photos were taken,
 * what resolution they really are, and how far they reach. Shown in every state so a disabled
 * Aerial card always says why.
 */
@Composable
fun AerialLegend(s: ImageryState, selected: Boolean, onShow: (BoundingBox) -> Unit) {
    val m = imageryPack(s)?.manifest
    Column(Modifier.padding(top = 12.dp, end = 8.dp).testTag("aerial-legend")) {
        Eyebrow(if (m != null) "Aerial photos · ${m.sourceTitle.substringBefore(" Rural")}" else "Aerial photos")
        m?.let { AerialText.facts(it).forEach { line -> Text(line, style = Type.mono) } }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).background(if (s is ImageryState.Ready) Alidade.Good else Alidade.Marker, CircleShape))
            Text(AerialText.status(s), style = Type.small, modifier = Modifier.weight(1f))
        }
        if (s is ImageryState.Ready && m != null) {
            Text(
                "Show the aerial area",
                style = Type.label.copy(color = Alidade.Fix, textDecoration = TextDecoration.Underline),
                modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { onShow(m.bounds) }.padding(vertical = 14.dp),
            )
        }
    }
}

/** Three stops sampled from the pack's own decoded pixels (sea, sand, bush), not an invented colour. */
fun aerialSwatch(s: ImageryState): Brush {
    val checks = imageryPack(s)?.manifest?.colourChecks.orEmpty()
    val order = listOf("blue", "bright", "dark")
    val stops = order.mapNotNull { n -> checks.firstOrNull { it.name == n }?.rgb?.let { Color(it[0], it[1], it[2]) } }
    return if (stops.size >= 2) Brush.horizontalGradient(stops) else SolidColor(Alidade.Line)
}
