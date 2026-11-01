package nz.bushline.app.imagery

import android.graphics.BitmapFactory
import android.os.SystemClock
import java.security.MessageDigest

/** What a decoder produced for the probe tile: size and the alpha plane, row-major, one byte per pixel. */
class DecodedAlpha(val width: Int, val height: Int, val alpha: ByteArray)

sealed interface DecodeVerdict {
    data class Supported(val millis: Double) : DecodeVerdict
    data class Unsupported(val reason: String) : DecodeVerdict
}

/**
 * Whether this device can draw the pack. MapLibre Native 13.7.1 for Android hands every raster
 * tile to android.graphics.BitmapFactory.decodeByteArray (default options) and has no codec of its
 * own, so the platform decoder is asked the same question with a real tile from the pack. Exact
 * alpha is required: a decoder that drops or blends AVIF transparency would paint black outside
 * coverage while looking "supported".
 */
object AvifSupport {
    fun platformDecode(bytes: ByteArray): DecodedAlpha? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        try {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            return DecodedAlpha(bmp.width, bmp.height, ByteArray(px.size) { (px[it] ushr 24).toByte() })
        } finally {
            bmp.recycle()
        }
    }

    fun check(tile: ByteArray?, probe: DecodeProbe, decode: (ByteArray) -> DecodedAlpha? = ::platformDecode): DecodeVerdict {
        tile ?: return DecodeVerdict.Unsupported("the pack's probe tile is missing")
        if (sha256(tile) != probe.sha256) return DecodeVerdict.Unsupported("the pack's probe tile does not match its manifest")
        val start = SystemClock.elapsedRealtimeNanos()
        val d = runCatching { decode(tile) }.getOrNull()
            ?: return DecodeVerdict.Unsupported("Android's image decoder on this device cannot read AVIF")
        val millis = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
        if (d.width != probe.width || d.height != probe.height) {
            return DecodeVerdict.Unsupported("AVIF decoded at ${d.width}×${d.height}, expected ${probe.width}×${probe.height}")
        }
        if (sha256(d.alpha) != probe.alphaSha256) {
            val opaque = d.alpha.count { it == 0xFF.toByte() }
            return DecodeVerdict.Unsupported("AVIF decoded without exact transparency ($opaque of ${probe.opaquePixels} opaque pixels)")
        }
        return DecodeVerdict.Supported(millis)
    }

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
