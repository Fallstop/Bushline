package nz.bushline.av1bench

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * One configured AV1 MediaCodec in synchronous ByteBuffer mode. Each tile is a self-contained key frame with its
 * own sequence header, so consecutive tiles of the same size can go through one session without a flush.
 */
class CodecSession(val name: String, val width: Int, val height: Int, csd: ByteArray, lowLatency: Boolean? = null,
                   priority: Int? = null, operatingRate: Int? = null) {
    // Initialisers run in order, so setupNs covers creation as well as configure and start.
    private val t0 = System.nanoTime()
    private val codec = MediaCodec.createByCodecName(name)
    private val info = MediaCodec.BufferInfo()
    private var pts = 0L
    var setupNs = 0L; private set
    /** Late frames from earlier timed-out requests; must stay zero for a valid run. */
    var stale = 0; private set

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AV1, width, height)
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 20)
        f.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
        // Without low latency, frame-threaded software decoders (dav1d) hold frames until more input arrives.
        val ll = lowLatency ?: codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AV1)
            .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
        if (ll) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        priority?.let { f.setInteger(MediaFormat.KEY_PRIORITY, it) }
        operatingRate?.let { f.setInteger(MediaFormat.KEY_OPERATING_RATE, it) }
        codec.configure(f, null, null, 0)
        codec.start()
        setupNs = System.nanoTime() - t0
    }

    private fun queue(payload: ByteArray, flags: Int = 0): Boolean {
        val i = codec.dequeueInputBuffer(0)
        if (i < 0) return false
        val buf = codec.getInputBuffer(i)!!
        buf.clear(); buf.put(payload)
        codec.queueInputBuffer(i, 0, payload.size, pts++, flags)
        return true
    }

    /** Decodes one frame with nothing else in flight; [use] sees the image before its buffer is returned. */
    fun <T> decode(payload: ByteArray, use: (Image) -> T): T {
        val deadline = System.nanoTime() + 2_000_000_000L
        val want = pts
        while (!queue(payload)) {
            check(System.nanoTime() < deadline) { "$name: no input buffer" }
            drainOne(1_000)?.let { (idx, _) -> codec.releaseOutputBuffer(idx, false); stale++ }
        }
        while (true) {
            check(System.nanoTime() < deadline) { "$name: no output within 2 s" }
            val (idx, p) = drainOne(5_000) ?: continue
            if (p != want) { codec.releaseOutputBuffer(idx, false); stale++; continue }
            try { return use(codec.getOutputImage(idx)!!) } finally { codec.releaseOutputBuffer(idx, false) }
        }
    }

    /** Returns (buffer index, pts) or null on timeout; format changes are absorbed. */
    private fun drainOne(timeoutUs: Long): Pair<Int, Long>? {
        val idx = codec.dequeueOutputBuffer(info, timeoutUs)
        if (idx >= 0) return idx to info.presentationTimeUs
        return null
    }

    /**
     * Keeps up to [depth] frames in flight and reports each output with its queue-to-output latency.
     * Output order equals input order for these intra-only streams; the pts check guards that.
     */
    fun pipeline(payloads: List<ByteArray>, depth: Int, use: (Int, Image, Long) -> Unit) {
        val base = pts
        val queuedAt = LongArray(payloads.size)
        var next = 0; var done = 0
        val deadline = System.nanoTime() + 60_000_000_000L
        while (done < payloads.size) {
            check(System.nanoTime() < deadline) { "$name: pipeline stalled at $done/${payloads.size}" }
            while (next < payloads.size && next - done < depth) {
                val t = System.nanoTime()
                if (!queue(payloads[next])) break
                queuedAt[next++] = t
            }
            val (idx, p) = drainOne(2_000) ?: continue
            val k = (p - base).toInt()
            check(k == done) { "$name: out of order output $k, expected $done" }
            try { use(k, codec.getOutputImage(idx)!!, System.nanoTime() - queuedAt[k]) } finally { codec.releaseOutputBuffer(idx, false) }
            done++
        }
    }

    fun outputFormat(): MediaFormat = codec.outputFormat

    fun close() {
        runCatching { codec.stop() }
        codec.release()
    }
}
