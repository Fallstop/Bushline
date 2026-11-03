package nz.bushline.av1bench

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** What the device says about its AV1 decoders, plus the runtime selection rule a production path would use. */
object Caps {
    fun av1Decoders(): List<MediaCodecInfo> = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AV1, true) } }

    /**
     * Candidate hardware decoder for 512 px 8-bit 4:2:0 tiles: vendor, hardware accelerated, not secure-only,
     * Main 8 profile, and the size supported. Monochrome support is not queryable and must be probed.
     */
    fun pickHardware(w: Int = 512, h: Int = 512): MediaCodecInfo? = av1Decoders().firstOrNull { info ->
        val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AV1)
        info.isHardwareAccelerated && !info.isSoftwareOnly && !info.isAlias &&
            !caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback) &&
            caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8 } &&
            caps.videoCapabilities?.isSizeSupported(w, h) == true
    }

    fun report(): JSONObject {
        val list = JSONArray()
        for (info in av1Decoders()) {
            val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AV1)
            val v = caps.videoCapabilities!!
            list.put(JSONObject()
                .put("name", info.name).put("canonical", info.canonicalName).put("alias", info.isAlias)
                .put("hardwareAccelerated", info.isHardwareAccelerated).put("softwareOnly", info.isSoftwareOnly)
                .put("vendor", info.isVendor)
                .put("maxInstances", caps.maxSupportedInstances)
                .put("profileLevels", JSONArray(caps.profileLevels.map { "p=0x%x l=0x%x".format(it.profile, it.level) }))
                .put("colorFormats", JSONArray(caps.colorFormats.toList()))
                .put("size512", v.isSizeSupported(512, 512))
                .put("widths", v.supportedWidths.toString()).put("heights", v.supportedHeights.toString())
                .put("alignment", "${v.widthAlignment}x${v.heightAlignment}")
                .put("fps512", runCatching { v.getSupportedFrameRatesFor(512, 512).toString() }.getOrNull())
                .put("achievable512", runCatching { v.getAchievableFrameRatesFor(512, 512)?.toString() }.getOrNull())
                .put("performancePoints", JSONArray(v.supportedPerformancePoints.orEmpty().map { it.toString() }))
                .put("lowLatency", caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))
                .put("adaptive", caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback))
                .put("secureRequired", caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)))
        }
        val device = JSONObject().put("model", Build.MODEL).put("soc", Build.SOC_MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("fingerprint", Build.FINGERPRINT).put("mediaPerformanceClass", Build.VERSION.MEDIA_PERFORMANCE_CLASS)
        return JSONObject().put("summary", JSONObject().put("device", device).put("picked", pickHardware()?.name))
            .put("decoders", list)
    }

    /** Opens sessions until creation fails or [max] is reached, recording setup cost and whether each one decodes. */
    fun instances(name: String, max: Int, tile: Tile): JSONObject {
        val open = ArrayList<CodecSession>()
        val setup = JSONArray(); val firstFrame = JSONArray()
        var failure: String? = null
        try {
            while (open.size < max) {
                val s = try { CodecSession(name, 512, 512, tile.avif.color.av1c) } catch (e: Exception) { failure = e.toString(); break }
                open += s; setup.put(s.setupNs / 1e6)
                val t0 = System.nanoTime()
                try { s.decode(tile.avif.color.data) { } } catch (e: Exception) { failure = "decode on #${open.size}: $e"; break }
                firstFrame.put((System.nanoTime() - t0) / 1e6)
            }
        } finally { open.forEach { it.close() } }
        return JSONObject().put("summary", JSONObject().put("codec", name).put("opened", open.size).put("failure", failure)
            .put("setupMs", setup).put("firstFrameMs", firstFrame))
    }
}
