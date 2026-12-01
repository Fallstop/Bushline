package nz.bushline.av1bench

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Entry point: `am instrument -w -e mode <mode> [-e key value ...] nz.bushline.av1bench/.Bench`.
 * Results go to the instrumentation status output and to files/results/<label>.json.
 */
class Bench : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val out = Bundle()
        try {
            val result = Runner(context, args).runAndSave()
            out.putString("summary", result.optJSONObject("summary")?.toString() ?: result.toString().take(4000))
            finish(Activity.RESULT_OK, out)
        } catch (e: Throwable) {
            Log.e(TAG, "bench failed", e)
            out.putString("error", Log.getStackTraceString(e))
            finish(Activity.RESULT_CANCELED, out)
        }
    }

    companion object {
        const val TAG = "av1bench"
        const val HW = "c2.google.av1.decoder"
        const val SW = "c2.android.av1-dav1d.decoder"
    }
}

/**
 * Same benchmark from a launched Activity, so it runs in the top-app cpuset and boosts like a map being panned:
 * `am start -n nz.bushline.av1bench/.BenchActivity --es mode decode ...`; writes files/results/<label>.json.
 */
class BenchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val args = intent.extras ?: Bundle()
        Thread {
            val dir = File(getExternalFilesDir(null), "results").apply { mkdirs() }
            val label = args.getString("label") ?: args.getString("mode") ?: "run"
            try { Runner(this, args).runAndSave() } catch (e: Throwable) {
                Log.e(Bench.TAG, "bench failed", e)
                File(dir, "$label.error").writeText(Log.getStackTraceString(e))
            }
            runOnUiThread { finish() }
        }.start()
    }
}

class Runner(private val context: Context, private val args: Bundle) {
    fun runAndSave(): JSONObject {
        val result = run()
        val label = args.getString("label") ?: args.getString("mode")!!
        val dir = File(context.getExternalFilesDir(null), "results").apply { mkdirs() }
        File(dir, "$label.json.tmp").apply { writeText(result.toString(1)); renameTo(File(dir, "$label.json")) }
        return result
    }

    private fun arg(k: String, d: String) = args.getString(k) ?: d

    private fun tiles(): List<Tile> {
        val groups = arg("groups", "").split(',').filter { it.isNotBlank() }
        val names = context.assets.list("")!!.filter { it.endsWith(".avif") }.sorted()
        return names.filter { n -> groups.isEmpty() || groups.any { n.startsWith("$it-") } }
            .map { n -> Tile(n, n.split('-').take(2).joinToString("-"), context.assets.open(n).use { it.readBytes() }) }
    }

    private fun route(spec: String, tiles: List<Tile>): Route = when {
        spec == "platform" -> PlatformRoute(arg("premul", "true").toBoolean())
        spec == "bmp" -> BmpRoute(tiles)
        else -> {
            // session:<color codec>[+<alpha codec>][:rgba] or pertile:...
            val (kind, rest) = spec.split(':', limit = 2)
            val parts = rest.split(':')
            val codecs = parts[0].split('+')
            CodecRoute(codecs[0], codecs.getOrElse(1) { SW }, perTile = kind == "pertile",
                toBitmap = parts.getOrNull(1) != "rgba", premultiplied = arg("premul", "true").toBoolean(),
                bilinear = arg("bilinear", "false").toBoolean(), priority = args.getString("priority")?.toInt(),
                operatingRate = args.getString("rate")?.toInt(), shareAlpha = arg("shareAlpha", "false").toBoolean())
        }
    }

    private fun run(): JSONObject = when (val mode = arg("mode", "caps")) {
        "caps" -> Caps.report()
        "instances" -> Caps.instances(arg("codec", HW), arg("max", "40").toInt(), tiles().first { it.avif.alpha == null })
        "dump" -> dump(tiles(), arg("routes", "platform").split(','))
        "decode" -> timed(tiles(), arg("route", "platform"))
        else -> error("unknown mode $mode")
    }

    /**
     * Decodes every selected tile through [spec] on `threads` threads for `seconds` (or `passes` passes),
     * recording per-tile wall latency. Warm-up passes are excluded.
     */
    private fun timed(tiles: List<Tile>, spec: String): JSONObject {
        val threads = arg("threads", "1").toInt()
        val seconds = arg("seconds", "0").toDouble()
        val passes = arg("passes", "1").toInt()
        val warmup = arg("warmup", "1").toInt()
        val routes = List(threads) { route(spec, tiles) }
        routes.forEach { r -> repeat(warmup) { tiles.forEach { t -> r.decode(t).recycle() } } }
        routes.forEach { r -> (r as? CodecRoute)?.stageNs?.values?.forEach { it.clear() } }
        val setupBefore = routes.sumOf { (it as? CodecRoute)?.setupNs ?: 0L }
        val sessionsBefore = routes.sumOf { (it as? CodecRoute)?.sessions ?: 0 }
        val lat = List(threads) { ArrayList<Long>() }
        val groupOf = List(threads) { ArrayList<String>() }
        val stop = AtomicBoolean(false)
        // Idle holds give the power trace a baseline in the same screen and process state as the run.
        Thread.sleep(arg("idleBeforeMs", "0").toLong())
        // The marker spans exactly the timed run; tools/energy.py reads codec-process CPU at its edges.
        val marker = File(context.getExternalFilesDir(null), "running").apply { writeText(spec) }
        val cpu0 = Process.getElapsedCpuTime()
        val t0 = SystemClock.elapsedRealtimeNanos()
        val workers = List(threads) { k ->
            Thread {
                var i = k * tiles.size / threads
                var n = 0L
                val limit = if (seconds > 0) Long.MAX_VALUE else passes.toLong() * tiles.size
                while (!stop.get() && n < limit) {
                    val t = tiles[(i++) % tiles.size]
                    val s = System.nanoTime()
                    routes[k].decode(t).recycle()
                    lat[k] += System.nanoTime() - s; groupOf[k] += t.group; n++
                }
            }.apply { start() }
        }
        if (seconds > 0) { Thread.sleep((seconds * 1000).toLong()); stop.set(true) }
        workers.forEach { it.join() }
        val t1 = SystemClock.elapsedRealtimeNanos()
        val wall = t1 - t0
        val cpu = Process.getElapsedCpuTime() - cpu0
        marker.delete()
        Thread.sleep(arg("idleAfterMs", "0").toLong())
        val setupNs = routes.sumOf { (it as? CodecRoute)?.setupNs ?: 0L } - setupBefore
        val sessions = routes.sumOf { (it as? CodecRoute)?.sessions ?: 0 } - sessionsBefore
        val stages = JSONObject()
        for (k in listOf("decode", "convert", "bitmap")) {
            val v = routes.flatMap { (it as? CodecRoute)?.stageNs?.get(k).orEmpty() }
            if (v.isNotEmpty()) stages.put(k, Stats.of(v))
        }
        routes.forEach { it.close() }
        val stale = routes.sumOf { (it as? CodecRoute)?.staleTotal ?: 0 }
        val all = lat.flatten()
        val groups = JSONObject()
        val byGroup = lat.indices.flatMap { k -> lat[k].indices.map { groupOf[k][it] to lat[k][it] } }.groupBy({ it.first }, { it.second })
        for ((g, v) in byGroup.toSortedMap()) groups.put(g, Stats.of(v))
        val summary = JSONObject().put("route", spec).put("threads", threads).put("tiles", all.size)
            .put("wallMs", wall / 1e6).put("tilesPerSec", all.size / (wall / 1e9)).put("appCpuMs", cpu)
            .put("appCpuMsPerTile", cpu.toDouble() / all.size).put("latency", Stats.of(all))
            .put("bootStartNs", t0).put("bootEndNs", t1).put("newSessions", sessions).put("staleFrames", stale).put("setupMsTotal", setupNs / 1e6)
            .put("javaHeapKb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024)
            .put("nativeHeapKb", Debug.getNativeHeapAllocatedSize() / 1024)
        summary.put("stages", stages).put("warmupTiles", warmup * tiles.size * threads)
        val settings = JSONObject()
        for (k in args.keySet()) settings.put(k, args.get(k)?.toString())
        summary.put("settings", settings)
        return JSONObject().put("summary", summary).put("groups", groups)
            .put("raw", JSONArray(all.map { it / 1000 })) // microseconds
    }

    /** Writes unpremultiplied RGBA for each tile and route, for host-side comparison against a reference decode. */
    private fun dump(tiles: List<Tile>, specs: List<String>): JSONObject {
        val dir = File(context.getExternalFilesDir(null), "dump").apply { mkdirs() }
        val res = JSONObject()
        for (spec in specs) {
            val tag = spec.replace(':', '_').replace('+', '_')
            val ok = JSONArray(); val failed = JSONObject()
            args.putString("premul", "false")
            route(spec, tiles).use { r ->
                for (t in tiles) {
                    try {
                        val bmp = r.decode(t)
                        val px = if (bmp === CodecRoute.EMPTY) (r as CodecRoute).lastPixels().copyOfRange(Bmp.HEADER, Bmp.size(512, 512)) else bmp.rgba().also { bmp.recycle() }
                        File(dir, "${t.name}.$tag.rgba").writeBytes(px); ok.put(t.name)
                    } catch (e: Throwable) { failed.put(t.name, e.toString()) }
                }
            }
            res.put(spec, JSONObject().put("ok", ok.length()).put("failed", failed))
        }
        return JSONObject().put("summary", res)
    }

    private companion object { const val HW = Bench.HW; const val SW = Bench.SW }
}

object Stats {
    fun of(ns: List<Long>): JSONObject {
        if (ns.isEmpty()) return JSONObject().put("n", 0)
        val s = ns.sorted()
        fun q(p: Double) = s[((s.size - 1) * p).toInt()] / 1e6
        return JSONObject().put("n", s.size).put("meanMs", s.average() / 1e6).put("p50Ms", q(0.5)).put("p90Ms", q(0.9)).put("p95Ms", q(0.95))
            .put("p99Ms", q(0.99)).put("maxMs", s.last() / 1e6).put("minMs", s.first() / 1e6)
    }
}
