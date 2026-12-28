package nz.bushline.app.library

import nz.bushline.app.download.DurableFiles
import nz.bushline.app.tracking.JournalBatch
import nz.bushline.app.tracking.SessionJournal
import nz.bushline.shared.geo.Nztm
import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.FixPolicy
import nz.bushline.shared.tracking.Height
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionRecord
import nz.bushline.shared.watch.WristWalk
import java.io.File
import java.io.IOException
import kotlin.random.Random

/** What came into the Library from a watch. It is told by its id, which is always the same for the same thing. */
internal object WristThings {
    private const val MARK = "watch-"

    fun walkId(started: Long) = "$MARK$started"
    fun routeId(id: Int) = "$MARK%08x".format(id)
    /** The id that [routeId] was made of, or null. */
    fun routeOf(id: String): Int? = id.removePrefix(MARK).takeIf { it != id && it.length == 8 }?.toUIntOrNull(16)?.toInt()
    fun isOne(id: String) = id.startsWith(MARK)

    /** Writes [walk] to [file] as a recording that has ended, with nothing left to sync. */
    fun write(file: File, id: String, started: Long, walk: WristWalk) {
        file.delete()
        val boot = id
        fun time(seconds: Long) = ClockReading(boot, maxOf(0, seconds - started) * 1_000_000_000, seconds * 1000)
        SessionJournal(file, JournalBatch(maxRecords = 10_000, maxBytes = 1 shl 20)).use { journal ->
            fun add(kind: RecordKind, at: ClockReading, fix: PositionFix? = null, policy: FixPolicy? = null) =
                journal.append(SessionRecord(journal.nextSequence, kind, at, id, fix = fix, fixPolicy = policy), durable = false)
            add(RecordKind.START, time(started), policy = FixPolicy())
            walk.points.forEachIndexed { i, point ->
                val at = time(point.time)
                val (lat, lon) = Nztm.inverse(point.at)
                if (point.starts && i > 0) add(RecordKind.GAP, at)
                add(RecordKind.FIX, at, PositionFix(lat, lon, at, "gps", isMock = false, altitude = point.height?.let { Height(it.toDouble(), HeightDatum.SOURCE_UNKNOWN) }))
            }
            add(RecordKind.STOP, time(maxOf(started, walk.points.lastOrNull()?.time ?: 0)))
        }
    }
}

/** What the Library remembers of its dealings with a watch: a number of its own, and what came from there and was deleted here. */
internal class WristNotes(private val file: File, private val disk: DurableFiles) {
    private class Kept(val number: Int? = null, val gone: Set<String> = emptySet())

    /** Null until it is read, and if it cannot be. Then nothing is taken from a watch, for it could be something deleted. */
    @Volatile private var kept: Kept? = null
    val number get() = kept?.number
    val gone get() = kept?.gone.orEmpty()

    /** The number, or nothing, is the first line. What is gone has a line each. */
    fun read() {
        val lines = if (file.isFile) file.readLines() else return Kept().let { kept = it }
        kept = Kept(lines.first().ifEmpty { null }?.toInt(), lines.drop(1).toSet())
    }

    /** Sees that there is a number. Never 0. */
    fun count() {
        val now = kept ?: throw IOException("Cannot read ${file.name}")
        if (now.number == null) keep(Kept(Random.nextInt(1, Int.MAX_VALUE), now.gone))
    }

    /** They do not come back. */
    fun bury(ids: Collection<String>) {
        val now = kept ?: return
        val new = ids.filter { WristThings.isOne(it) && it !in now.gone }
        if (new.isNotEmpty()) keep(Kept(now.number, now.gone + new))
    }

    private fun keep(next: Kept) {
        disk.write(file, (listOf(next.number ?: "") + next.gone).joinToString("\n").toByteArray())
        kept = next
    }
}
