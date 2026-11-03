package nz.bushline.av1bench

import android.media.Image
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Yuv {
    init { System.loadLibrary("av1bench") }

    @JvmStatic external fun convert(
        y: ByteBuffer, yStride: Int, u: ByteBuffer, v: ByteBuffer, uvStride: Int, uvPixel: Int, w: Int, h: Int,
        a: ByteBuffer?, aStride: Int, matrix: Int, full: Boolean, bilinear: Boolean, bgra: Boolean, premultiply: Boolean,
        out: ByteArray, outOffset: Int,
    )

    /** CICP matrix 1 is BT.709; everything else Bushline writes (6, BT.601) uses BT.601. */
    fun convert(color: Image, alpha: Image?, nclx: Nclx?, out: ByteArray, offset: Int, bgra: Boolean,
                bilinear: Boolean = false, premultiply: Boolean = false) {
        val p = color.planes
        require(p[1].rowStride == p[2].rowStride && p[1].pixelStride == p[2].pixelStride) { "Unequal chroma planes" }
        val crop = color.cropRect
        val w = crop.width(); val h = crop.height()
        val a = alpha?.planes?.get(0)
        Yuv.convert(p[0].buffer, p[0].rowStride, p[1].buffer, p[2].buffer, p[1].rowStride, p[1].pixelStride, w, h,
            a?.buffer, a?.rowStride ?: 0, if (nclx?.matrix == 1) 1 else 0, nclx?.fullRange ?: false, bilinear, bgra,
            premultiply, out, offset)
    }
}

/** Uncompressed 32-bit top-down BMP that BitmapFactory decodes without entropy decoding. */
object Bmp {
    const val HEADER = 14 + 108

    fun header(out: ByteArray, w: Int, h: Int, alpha: Boolean) {
        val b = ByteBuffer.wrap(out, 0, HEADER).order(ByteOrder.LITTLE_ENDIAN)
        b.put('B'.code.toByte()).put('M'.code.toByte()).putInt(HEADER + w * h * 4).putInt(0).putInt(HEADER)
        b.putInt(108).putInt(w).putInt(-h).putShort(1).putShort(32).putInt(3).putInt(w * h * 4)
        b.putInt(2835).putInt(2835).putInt(0).putInt(0)
        // BGRA byte order; a zero alpha mask tells the decoder the image is opaque.
        b.putInt(0x00ff0000).putInt(0x0000ff00).putInt(0x000000ff).putInt(if (alpha) 0xff000000.toInt() else 0)
        b.putInt(0x73524742) // 'sRGB'
        repeat(9 + 3) { b.putInt(0) }
    }

    fun size(w: Int, h: Int) = HEADER + w * h * 4
}
