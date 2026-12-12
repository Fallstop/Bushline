package nz.bushline.app.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import nz.bushline.app.theme.Alidade
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Offline areas on the map while Offline maps is open ([AreaFeatures]): each ring with its name, the calm
 * tone of an area that is ready, and a download's pieces filling in as they become durable.
 */
object AreaOverlay {
    private const val SRC = "bl-areas"
    const val HIT = "bl-areas-hit"
    private const val FLASH = "bl-areas-flash"
    private const val BELOW = "doc-track-halo"
    private const val LABELS_BELOW = "position-accuracy"

    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)
    private fun kind(k: String) = eq(get("k"), literal(k))
    private fun state(vararg s: String) = Expression.`in`(get("s"), literal(s))

    /** Running pieces are fix blue; anything stopped greys, so a frozen fill never reads as progress. */
    private val tone = switchCase(state("running"), literal(hex(Alidade.Fix)), state("ready"), literal(hex(Alidade.Ink)), literal(hex(Alidade.Ink3)))
    private val edge = switchCase(
        state("running", "waiting"), literal(hex(Alidade.Fix)), state("failed"), literal(hex(Alidade.MarkerInk)),
        state("paused"), literal(hex(Alidade.Ink3)), literal(hex(Alidade.Ink)),
    )

    fun install(s: Style) {
        if (s.getSource(SRC) != null) return
        s.addSource(GeoJsonSource(SRC))
        val below = BELOW.takeIf { s.getLayer(it) != null }
        fun add(l: Layer, under: String? = below) { if (under != null && s.getLayer(under) != null) s.addLayerBelow(l, under) else s.addLayer(l) }
        add(FillLayer("bl-areas-fill", SRC).withProperties(fillColor(tone), fillOpacity(toNumber(get("o"))), fillAntialias(false))
            .withFilter(any(kind("area"), kind("fill"))))
        add(FillLayer(FLASH, SRC).withProperties(fillColor(hex(Alidade.Fix)), fillOpacity(0f)).withFilter(eq(get("id"), literal(""))))
        // Dashed, so the squares still to come never pass for the map's own grid lines.
        add(LineLayer("bl-areas-cell", SRC).withProperties(lineColor(hex(Alidade.Fix)), lineWidth(1.2f), lineOpacity(0.85f),
            lineDasharray(arrayOf(2f, 2f))).withFilter(kind("cell")))
        add(LineLayer("bl-areas-casing", SRC).withProperties(lineColor("#ffffff"), lineOpacity(0.85f), lineJoin(Property.LINE_JOIN_ROUND),
            lineWidth(switchCase(eq(get("c"), literal(1)), literal(6f), literal(4.4f)))).withFilter(kind("area")))
        val width = switchCase(eq(get("c"), literal(1)), literal(2.6f), literal(1.8f))
        add(LineLayer("bl-areas-edge", SRC).withProperties(lineColor(edge), lineWidth(width), lineJoin(Property.LINE_JOIN_ROUND))
            .withFilter(all(kind("area"), state("ready", "running", "failed"))))
        add(LineLayer("bl-areas-edge-dashed", SRC).withProperties(lineColor(edge), lineWidth(width), lineDasharray(arrayOf(2.5f, 1.8f)))
            .withFilter(all(kind("area"), state("queued", "waiting", "paused"))))
        add(LineLayer("bl-areas-now", SRC).withProperties(lineColor(hex(Alidade.Fix)), lineWidth(2.4f), lineJoin(Property.LINE_JOIN_ROUND))
            .withFilter(kind("now")))
        add(FillLayer(HIT, SRC).withProperties(fillOpacity(0f)).withFilter(kind("area")))
        add(SymbolLayer("bl-areas-label", SRC).withProperties(
            textField(get("t")), textFont(arrayOf("Noto Sans Medium")), textSize(12.5f), textColor(hex(Alidade.Ink)),
            textHaloColor("rgba(250,249,247,0.95)"), textHaloWidth(1.8f), textMaxWidth(9f), textPadding(6f),
        ).withFilter(kind("area")), LABELS_BELOW)
    }

    fun set(s: Style, json: String) { s.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json) }

    /** A finished download's moment: the area washes blue and settles back over 1.6 s. */
    suspend fun flash(s: Style, id: String) {
        val l = s.getLayerAs<FillLayer>(FLASH) ?: return
        l.setFilter(all(kind("area"), eq(get("id"), literal(id))))
        val start = System.nanoTime()
        while (true) {
            val t = (System.nanoTime() - start) / 1.6e9
            if (t >= 1) break
            // Rises fast, then eases out.
            val o = if (t < 0.12) t / 0.12 else (1 - (t - 0.12) / 0.88).let { it * it }
            l.setProperties(fillOpacity((0.45 * o).toFloat()))
            kotlinx.coroutines.delay(32)
            if (!s.isFullyLoaded) return
        }
        l.setProperties(fillOpacity(0f))
    }
}
