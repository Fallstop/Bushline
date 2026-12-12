package nz.bushline.app.download

import nz.bushline.app.BuildConfig
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Debug builds only: `adb shell setprop debug.bushline.kbps 2000` caps area downloads at that many kilobytes a
 * second, read when the app starts, so a download can be watched and photographed part-way. The emulator's own
 * network speed setting does not reach the map server. Release builds never wrap the transport.
 */
object DebugThrottle {
    private val bytesPerSecond by lazy {
        runCatching { ProcessBuilder("getprop", "debug.bushline.kbps").start().inputStream.bufferedReader().use { it.readText().trim() } }
            .getOrNull()?.toLongOrNull()?.takeIf { it > 0 }?.times(1000)
    }

    fun wrap(t: DownloadTransport): DownloadTransport {
        if (!BuildConfig.DEBUG) return t
        return DownloadTransport { path, headers ->
            val r = t.get(path, headers)
            val perSecond = bytesPerSecond ?: return@DownloadTransport r
            object : HttpResponse by r {
                override val body: InputStream get() = Slow(r.body, perSecond)
            }
        }
    }

    private class Slow(input: InputStream, private val perSecond: Long) : FilterInputStream(input) {
        private val start = System.nanoTime()
        private var read = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, minOf(len, 16 * 1024))
            if (n > 0) {
                read += n
                val due = read * 1_000_000_000L / perSecond - (System.nanoTime() - start)
                if (due > 0) Thread.sleep(due / 1_000_000, (due % 1_000_000).toInt())
            }
            return n
        }
    }
}
