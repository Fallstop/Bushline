package nz.bushline.app.shell

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import nz.bushline.app.imagery.ImageryManifest
import nz.bushline.app.imagery.ImageryState
import nz.bushline.app.imagery.imageryPack
import nz.bushline.app.theme.Alidade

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

    /** Capture dates, true source resolution (never the drawn resolution) and reach. */
    fun facts(m: ImageryManifest) = listOf(
        "Photos ${m.captureNz}",
        "${fmt(m.sourceResolutionMetres)} m source",
        "${"%.1f".format(m.coverageAreaKm2)} km² around Anchorage",
    )

    private fun fmt(v: Double) = "%.2f".format(v)
}

/** Three stops sampled from the pack's own decoded pixels (sea, sand, bush), not an invented colour. */
fun aerialSwatch(s: ImageryState): Brush {
    val checks = imageryPack(s)?.manifest?.colourChecks.orEmpty()
    val order = listOf("blue", "bright", "dark")
    val stops = order.mapNotNull { n -> checks.firstOrNull { it.name == n }?.rgb?.let { Color(it[0], it[1], it[2]) } }
    return if (stops.size >= 2) Brush.linearGradient(stops) else SolidColor(Alidade.Line)
}
