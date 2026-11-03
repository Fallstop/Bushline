package nz.bushline.app.map

import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.MutableStateFlow
import nz.bushline.app.theme.Alidade
import nz.bushline.shared.geo.LatLon
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The point under the finger on an elevation profile, as an ochre mark on the map. It is set many
 * times a second while scrubbing, so it bypasses the shell state and goes straight to the style.
 */
object ProfileMarker {
    val at = MutableStateFlow<LatLon?>(null)
    private const val SOURCE = "bl-profile-cursor"
    private const val BELOW = "position-accuracy"

    fun install(s: Style) {
        if (s.getSource(SOURCE) != null) return
        s.addSource(GeoJsonSource(SOURCE))
        val dot = CircleLayer("$SOURCE-dot", SOURCE).withProperties(
            PropertyFactory.circleRadius(7f), PropertyFactory.circleColor("#%06X".format(Alidade.Marker.toArgb() and 0xFFFFFF)),
            PropertyFactory.circleStrokeColor("#ffffff"), PropertyFactory.circleStrokeWidth(2.5f),
        )
        if (s.getLayer(BELOW) != null) s.addLayerBelow(dot, BELOW) else s.addLayer(dot)
    }

    fun show(s: Style, p: LatLon?) {
        if (!s.isFullyLoaded) return
        s.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(p?.let(AlidadeStyle::pointGeoJson) ?: AlidadeStyle.EMPTY)
    }
}
