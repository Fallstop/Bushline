package nz.bushline.app.elevation

import nz.bushline.shared.elevation.ElevationGrid
import nz.bushline.shared.elevationpolicy.AnchorageTerrain as Canonical
import nz.bushline.shared.elevationpolicy.TerrainAdapter
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CharacterCodingException

/** Only these trusted immutable identities reach the caller's storage resolver. */
enum class CanonicalTerrainObject(val sha256: String, val encodedBytes: Int, val objectName: String) {
    HEIGHTS(Canonical.HEIGHT_HASH, Canonical.HEIGHT_BYTES, "${Canonical.HEIGHT_HASH}.bin.gz"),
    VALIDITY(Canonical.MASK_HASH, Canonical.MASK_BYTES, "${Canonical.MASK_HASH}.valid.gz"),
}

fun interface TerrainObjectResolver {
    /** Return a fresh stream. The loader closes it, including on every failure. */
    fun open(objectId: CanonicalTerrainObject): InputStream
}

/** No network, path resolution, installation or UI. Caller owns storage and worker scheduling. */
object CanonicalTerrainLoader {
    fun load(manifest: InputStream, objects: TerrainObjectResolver): TerrainAdapter =
        TerrainAdapter(loadGrid(manifest, objects))

    fun loadGrid(manifest: InputStream, objects: TerrainObjectResolver): ElevationGrid {
        try {
            val bytes = BoundedTerrainBytes.read(manifest, CanonicalTerrainManifest.MAX_BYTES, false)
            try { CanonicalTerrainManifest.validate(bytes) }
            catch (e: ElevationLoadException) { throw e }
            catch (e: CharacterCodingException) { throw ElevationLoadException(ElevationLoadException.Reason.MANIFEST, e) }
            catch (e: IllegalArgumentException) { throw ElevationLoadException(ElevationLoadException.Reason.MANIFEST, e) }
            catch (e: NoSuchElementException) { throw ElevationLoadException(ElevationLoadException.Reason.MANIFEST, e) }
            fun read(id: CanonicalTerrainObject, decodedSize: Int): ByteArray {
                val encoded = BoundedTerrainBytes.read(objects.open(id), id.encodedBytes, true)
                BoundedTerrainBytes.verify(encoded, id.sha256)
                return BoundedTerrainBytes.inflate(encoded, decodedSize)
            }
            val heights = read(CanonicalTerrainObject.HEIGHTS, Canonical.DECODED_HEIGHT_BYTES)
            val mask = read(CanonicalTerrainObject.VALIDITY, Canonical.DECODED_MASK_BYTES)
            val grid = try { ElevationGrid(Canonical.spec, Canonical.provenance, heights, mask) }
                catch (e: IllegalArgumentException) { throw ElevationLoadException(ElevationLoadException.Reason.DECODED, e) }
            if (grid.validPosts != Canonical.VALID_POSTS) reject(ElevationLoadException.Reason.DECODED)
            return grid
        } catch (e: IOException) { throw ElevationLoadException(ElevationLoadException.Reason.IO, e) }
    }
}
