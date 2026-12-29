package nz.bushline.app.shell

import nz.bushline.app.download.DurableFiles
import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.SavedRoute
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A private checkpoint between edits. No GPS history, routed vertices or undo stack. When editing
 * a saved GPX, bind only to the exact version it came from so a stale backup can never overwrite
 * a newer file, lose an imported leg, or resurrect a deleted route.
 */
class DraftStore(private val file: File, private val disk: DurableFiles = DurableFiles()) {
    @Synchronized fun save(draft: PlanDraft?) {
        if (draft == null || draft.measuring || draft.points.isEmpty()) {
            if (file.exists()) disk.delete(file)
            return
        }
        require(draft.points.size <= MAX_POINTS)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(VERSION)
            out.writeUTF(draft.routeId.orEmpty())
            out.writeLong(draft.baseUpdated ?: -1)
            out.writeUTF(draft.sourceTrack.orEmpty())
            out.writeBoolean(draft.reversed)
            out.writeBoolean(draft.arriving)
            out.writeUTF(draft.name)
            out.writeBoolean(draft.follow)
            out.writeInt(draft.legModes.size)
            draft.legModes.forEach { (i, follow) -> out.writeInt(i); out.writeBoolean(follow) }
            out.writeInt(draft.points.size)
            draft.points.forEachIndexed { i, p ->
                out.writeDouble(p.lat)
                out.writeDouble(p.lon)
                out.writeDouble(p.ele ?: Double.NaN)
                out.writeUTF(draft.pointNames[i].orEmpty())
            }
        }
        disk.write(file, bytes.toByteArray())
    }

    @Synchronized fun load(routes: List<SavedRoute>, open: (SavedRoute) -> SavedRoute = { it }): PlanDraft? {
        if (!file.isFile) return null
        require(file.length() <= 8 * 1024 * 1024)
        return file.inputStream().use { raw ->
            DataInputStream(GZIPInputStream(raw)).use { input ->
                val version = input.readInt().also { require(it in 1..VERSION) }
                val id = input.readUTF()
                val revision = input.readLong()
                val track = if (version >= 2) input.readUTF().ifEmpty { null } else null
                val reversed = version >= 2 && input.readBoolean()
                val arriving = version >= 4 && input.readBoolean()
                val base = if (id.isEmpty()) PlanDraft() else {
                    val route = routes.firstOrNull { it.id == id && it.updatedMillis == revision } ?: return null
                    PlanMath.editDraft(open(route))
                }
                val name = input.readUTF()
                val follow = input.readBoolean()
                val modes = if (version >= 3) buildMap {
                    repeat(input.readInt().also { require(it in 0 until MAX_POINTS) }) {
                        require(put(input.readInt(), input.readBoolean()) == null)
                    }
                } else base.legModes
                val count = input.readInt().also { require(it in 1..MAX_POINTS) }
                require(modes.keys.all { it in 0 until count - 1 })
                val labels = mutableMapOf<Int, String>()
                var budget = 1_000_000
                val points = List(count) { i ->
                    val p = LatLon(input.readDouble(), input.readDouble(), input.readDouble().takeIf(Double::isFinite))
                    val label = input.readUTF()
                    budget -= label.length
                    require(budget >= 0)
                    if (label.isNotEmpty()) labels[i] = label
                    p
                }
                require(input.read() == -1)
                for (i in PlanMath.pinned(base)) require(points.getOrNull(i) == base.points[i])
                base.copy(name = name, points = points, follow = follow, pointNames = labels, legModes = modes,
                    sourceTrack = track.takeIf { id.isEmpty() }, reversed = reversed, arriving = arriving)
            }
        }
    }

    private companion object {
        const val VERSION = 4
        const val MAX_POINTS = 100_000
    }
}

/** Selecting a point, panning and opening tools do not write to storage. */
internal fun sameDraft(a: PlanDraft?, b: PlanDraft?) = a === b || (a != null && b != null &&
    a.routeId == b.routeId && a.baseUpdated == b.baseUpdated && a.name == b.name && a.follow == b.follow &&
    a.sourceTrack == b.sourceTrack && a.reversed == b.reversed && a.arriving == b.arriving && a.points == b.points &&
    a.pointNames == b.pointNames && a.legModes == b.legModes)
