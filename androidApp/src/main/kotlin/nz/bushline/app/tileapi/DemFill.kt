package nz.bushline.app.tileapi

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import nz.bushline.shared.elevation.DemEncoding
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream

/**
 * MapLibre Native 13.7.1 decodes raster-dem tiles with BitmapFactory's premultiplied default, so an alpha-0
 * no-data pixel reaches the hillshade as RGB 0, which the `mapbox` encoding reads as −10,000 m. Every coast
 * and survey edge then drew a false cliff (review finding #29, seen on Android 16). The stock SDK uses
 * this compatibility interceptor. Bushline's build handles the mask directly in native DEMData.
 * Profiles always use the plain client so their gaps stay gaps.
 */
class DemFillInterceptor(
    /** The 0 m colour of a release layer MapLibre draws as relief, or null for any other layer. */
    private val seaLevel: (layer: String) -> Int?,
) : Interceptor {
    private val route = Regex("/v1/r/[^/]+/t/([^/]+)/\\d+/\\d+/\\d+")

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val layer = route.matchEntire(chain.request().url.encodedPath)?.groupValues?.get(1) ?: return response
        val rgb = seaLevel(layer) ?: return response
        if (response.code != 200) return response
        return response.use { r ->
            val bytes = r.body!!.bytes()
            val filled = DemFill.png(bytes, rgb)
            r.newBuilder().removeHeader("Content-Length")
                .body(if (filled == null) bytes.toResponseBody(r.body!!.contentType()) else filled.toResponseBody(PNG)).build()
        }
    }

    private companion object { val PNG = "image/png".toMediaType() }
}

object DemFill {
    fun seaLevel(encoding: DemEncoding): Int = Math.round(-encoding.baseShift / encoding.interval).toInt().also {
        require(it in 0..0xFFFFFF) { "0 m is outside the encoding" }
    }

    /** Sets every pixel that is not fully opaque to opaque [rgb]; false when there was none, so nothing changed. */
    fun fill(argb: IntArray, rgb: Int): Boolean {
        var changed = false
        for (i in argb.indices) if (argb[i] ushr 24 != 0xFF) { argb[i] = OPAQUE or rgb; changed = true }
        return changed
    }

    /** The tile as a lossless PNG with no-data filled, or null when it has none or does not decode. */
    fun png(bytes: ByteArray, rgb: Int): ByteArray? {
        val options = BitmapFactory.Options().apply { inPremultiplied = false }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try {
            val w = bitmap.width
            val h = bitmap.height
            val argb = IntArray(w * h)
            bitmap.getPixels(argb, 0, w, 0, 0, w, h)
            if (!fill(argb, rgb)) return null
            val opaque = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
            try {
                return ByteArrayOutputStream(bytes.size * 2).also { opaque.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally { opaque.recycle() }
        } finally { bitmap.recycle() }
    }

    private const val OPAQUE = 0xFF shl 24
}
