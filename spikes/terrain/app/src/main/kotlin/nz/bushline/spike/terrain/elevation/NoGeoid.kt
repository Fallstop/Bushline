package nz.bushline.spike.terrain.elevation

import earth.worldwind.geom.Angle
import earth.worldwind.globe.geoid.Geoid

/**
 * Replaces WorldWind's default EGM96 geoid. WorldWind adds `geoid.getOffset` to every terrain height, so a
 * non-zero geoid on already-ellipsoidal heights would double-apply an offset.
 */
object NoGeoid : Geoid {
    override val displayName = "None (heights are WGS84 ellipsoidal)"
    override fun getOffset(latitude: Angle, longitude: Angle) = 0f
}

class UnsupportedVerticalReferenceException(message: String) : IllegalStateException(message)

/** Chooses the globe geoid for a height convention, failing closed for anything the spike cannot honour. */
fun geoidFor(provenance: ElevationProvenance): Geoid = when (val ref = provenance.verticalReference) {
    VerticalReference.Wgs84Ellipsoidal -> NoGeoid
    is VerticalReference.Orthometric -> throw UnsupportedVerticalReferenceException(
        "'${provenance.sourceId}' is orthometric (${ref.datumName}); convert to ellipsoidal heights offline or " +
            "add a Geoid adapter for ${ref.geoidModelName ?: "its geoid model"} before rendering."
    )
    VerticalReference.Unknown -> throw UnsupportedVerticalReferenceException(
        "'${provenance.sourceId}' has no verified vertical datum; refusing to render absolute terrain."
    )
}
