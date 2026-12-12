package nz.bushline.app.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import nz.bushline.app.tileapi.AreaStore
import nz.bushline.app.topo.TopoPins
import java.util.concurrent.atomic.AtomicReference

/** Manual checks are local, cancellable, and run on the area command thread.
 * No second pass is needed at launch for unchanged verified archives. */
internal class AreaCheck {
    data class Result(val id: String, val phase: Phase, val percent: Int = 0)
    enum class Phase { Reading, Ready, Damaged, Stopped, Failed, Busy }
    private val current = AtomicReference<String?>(null)
    private val state = MutableStateFlow<Result?>(null)
    val progress = state.asStateFlow()

    fun cancel(id: String) { current.getAndUpdate { it?.takeUnless { active -> active == id } } }
    fun clear(id: String) {
        cancel(id)
        val shown = state.value
        if (shown?.id == id) state.compareAndSet(shown, null)
    }

    fun start(id: String, busy: Boolean, store: AreaStore, pins: TopoPins, snap: StoreSnap, expectsTopo: Boolean) {
        val receipt = snap.installed[id] ?: return
        if (busy || id in snap.jobs || snap.topoPending(id) != null) {
            state.value = Result(id, Phase.Busy)
            return
        }
        val topo = snap.topo.areas[id]?.installed
        val total = receipt.manifest.totalUniqueBytes + (topo?.bytes ?: 0L)
        var done = 0L
        var next = 0L
        current.set(id)
        state.value = Result(id, Phase.Reading)
        val check = {
            if (current.get() != id) throw Stopped()
        }
        val report: (Long) -> Unit = { size ->
            done += size
            val now = System.nanoTime()
            if (now >= next) {
                next = now + 100_000_000L
                state.value = Result(id, Phase.Reading, (done.toDouble() / total.coerceAtLeast(1) * 100).toInt().coerceIn(0, 99))
            }
        }
        val result = try {
            try {
                store.store.verifyArea(id, check, report)
                if (topo != null) pins.verify(id, check, report)
                check()
            } finally {
                // A bad object already found must stop serving tiles even if
                // the user cancelled while checking a later file.
                store.refresh()
            }
            val bad = store.store.missingObjects()
            val broken = receipt.manifest.components.any { it.objectRef.sha256 in bad }
            val status = if (topo == null) null else pins.status().areas[id]?.installed
            val missing = (expectsTopo && status == null) || status?.missingIndex == true || (status?.missing ?: 0L) != 0L
            if (broken || missing) Phase.Damaged else Phase.Ready
        } catch (_: Stopped) {
            Phase.Stopped
        } catch (e: Exception) {
            android.util.Log.w("OfflineAreas", "Could not check saved map", e)
            Phase.Failed
        } finally {
            current.set(null)
        }
        state.value = Result(id, result)
    }

    private class Stopped : Exception()
}
