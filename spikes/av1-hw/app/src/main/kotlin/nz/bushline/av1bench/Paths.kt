package nz.bushline.av1bench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer

class Tile(val name: String, val group: String, val bytes: ByteArray) {
    val avif = Avif.parse(bytes)
}

/** A decode route from AVIF bytes to a Bitmap, the object MapLibre's `decodeImage` ends with. */
interface Route : AutoCloseable {
    val label: String
    fun decode(t: Tile): Bitmap
    override fun close() {}
}

/** Today's path: MapLibre calls BitmapFactory.decodeByteArray with no options. */
class PlatformRoute(private val premultiplied: Boolean = true) : Route {
    override val label = "platform"
    override fun decode(t: Tile): Bitmap {
        val o = BitmapFactory.Options().apply { inPremultiplied = premultiplied }
        return requireNotNull(BitmapFactory.decodeByteArray(t.bytes, 0, t.bytes.size, o)) { "platform failed ${t.name}" }
    }
}

/**
 * App-owned decode: AV1 through MediaCodec, YUV to BGRA in native code, then an uncompressed BMP handed to
 * BitmapFactory exactly as the tile interceptor would hand it to MapLibre.
 * [perTile] recreates the codecs for every tile, as the platform's CrabbyAvif does; otherwise sessions are kept.
 */
class CodecRoute(
    private val colorCodec: String,
    private val alphaCodec: String,
    private val perTile: Boolean = false,
    private val toBitmap: Boolean = true,
    private val premultiplied: Boolean = true,
    private val bilinear: Boolean = false,
    private val priority: Int? = null,
    private val operatingRate: Int? = null,
    /** Decode alpha items on the colour session too: one instance per route, alternating 4:2:0 and 4:0:0 headers. */
    private val shareAlpha: Boolean = false,
) : Route {
    override val label = buildString {
        append(if (perTile) "pertile:" else "session:"); append(colorCodec); append("+"); append(alphaCodec)
        if (!toBitmap) append(":rgba")
    }
    private var color: CodecSession? = null
    private var alpha: CodecSession? = null
    private var buffer = ByteArray(0)
    var setupNs = 0L; private set
    var sessions = 0; private set
    var staleTotal = 0; private set
    /** Per-tile stage times: waiting for decoded frames, YUV conversion, BitmapFactory on the BMP. */
    val stageNs = mapOf("decode" to ArrayList<Long>(), "convert" to ArrayList<Long>(), "bitmap" to ArrayList<Long>())
    private fun CodecSession.retire() { staleTotal += stale; close() }
    fun staleNow() = staleTotal + (color?.stale ?: 0) + (alpha?.stale ?: 0)

    private fun session(current: CodecSession?, name: String, t: Tile, item: Av1Item): CodecSession {
        if (current != null && !perTile && current.width == t.avif.width && current.height == t.avif.height) return current
        current?.retire()
        return CodecSession(name, t.avif.width, t.avif.height, item.av1c, priority = priority, operatingRate = operatingRate).also { setupNs += it.setupNs; sessions++ }
    }

    fun lastPixels(): ByteArray = buffer

    /** Decodes into the reused buffer: a complete BMP when [toBitmap], else raw RGBA after the header gap. */
    fun bmp(t: Tile): ByteArray {
        val a = t.avif
        val size = Bmp.size(a.width, a.height)
        if (buffer.size != size) buffer = ByteArray(size)
        val c = session(color, colorCodec, t, a.color).also { color = it }
        val al = a.alpha
        var convertNs = 0L
        val t0 = System.nanoTime()
        fun convert(img: android.media.Image, aimg: android.media.Image?) {
            val c0 = System.nanoTime()
            Yuv.convert(img, aimg, a.nclx, buffer, Bmp.HEADER, toBitmap, bilinear)
            convertNs = System.nanoTime() - c0
        }
        if (al == null) {
            c.decode(a.color.data) { img -> convert(img, null) }
        } else {
            val s = if (shareAlpha) c else session(alpha, alphaCodec, t, al).also { alpha = it }
            s.decode(al.data) { aimg -> c.decode(a.color.data) { img -> convert(img, aimg) } }
        }
        stageNs.getValue("decode") += System.nanoTime() - t0 - convertNs
        stageNs.getValue("convert") += convertNs
        if (perTile) { color?.retire(); color = null; alpha?.retire(); alpha = null }
        if (toBitmap) Bmp.header(buffer, a.width, a.height, al != null)
        return buffer
    }

    override fun decode(t: Tile): Bitmap {
        bmp(t)
        if (!toBitmap) return EMPTY
        val o = BitmapFactory.Options().apply { inPremultiplied = premultiplied }
        val b0 = System.nanoTime()
        return requireNotNull(BitmapFactory.decodeByteArray(buffer, 0, buffer.size, o)) { "BMP decode failed ${t.name}" }
            .also { stageNs.getValue("bitmap") += System.nanoTime() - b0 }
    }

    override fun close() { color?.retire(); alpha?.retire(); color = null; alpha = null }

    companion object { val EMPTY: Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
}

/** Only the BMP hand-off: what BitmapFactory costs once the app already holds BGRA pixels. */
class BmpRoute(tiles: List<Tile>) : Route {
    override val label = "bmp-only"
    // At most 32 distinct 1 MiB BMPs, reused cyclically, so the spike runs in a normal heap like the app.
    private val bmps = ArrayList<ByteArray>()
    private var next = 0
    init {
        CodecRoute("c2.android.av1-dav1d.decoder", "c2.android.av1-dav1d.decoder").use { r ->
            for (t in tiles.take(32)) { r.bmp(t); Bmp.header(r.lastPixels(), t.avif.width, t.avif.height, t.avif.alpha != null); bmps += r.lastPixels().copyOf() }
        }
    }
    override fun decode(t: Tile): Bitmap {
        val b = bmps[next++ % bmps.size]
        return BitmapFactory.decodeByteArray(b, 0, b.size)!!
    }
}

fun Bitmap.rgba(): ByteArray = ByteArray(byteCount).also { copyPixelsToBuffer(ByteBuffer.wrap(it)) }
