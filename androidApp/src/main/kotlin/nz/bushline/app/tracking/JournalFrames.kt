package nz.bushline.app.tracking

import nz.bushline.shared.tracking.ClockReading
import nz.bushline.shared.tracking.Height
import nz.bushline.shared.tracking.HeightDatum
import nz.bushline.shared.tracking.PositionFix
import nz.bushline.shared.tracking.ProgressCandidate
import nz.bushline.shared.tracking.ProjectionStatus
import nz.bushline.shared.tracking.RecordKind
import nz.bushline.shared.tracking.SessionCodec
import nz.bushline.shared.tracking.SessionRecord
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * One codec per journal. START and RESUME are self-contained and give subsequent BFX1 positions
 * their session and boot ID. Positions never depend on a previous position. A record that doesn't
 * fit uses the original JSON, which can be mixed freely with binary frames. No quantisation.
 */
internal class JournalFrames {
    private var session = ""
    private var boot = ""
    private val scratch = ByteBuffer.allocate(256)

    private fun remember(record: SessionRecord) {
        if (record.kind == RecordKind.START || record.kind == RecordKind.RESUME) {
            session = record.sessionId
            boot = record.time.bootId
        }
    }

    fun encode(record: SessionRecord): ByteArray {
        val f = record.fix
        val source = when (f?.source) { "gps" -> 1; "fused" -> 2; "network" -> 3; else -> 0 }
        if (record.kind != RecordKind.FIX || f == null || source == 0 || record.schemaVersion != 1 ||
            record.sessionId != session || f.time.bootId != boot || record.time.bootId != boot ||
            record.section != null || record.fixPolicy != null || record.progressPolicy != null || record.gap != null
        ) {
            val bytes = SectionFrame.encode(record) ?: SessionCodec.encode(record).toByteArray()
            remember(record)
            return bytes
        }

        val p = record.progress
        val flags = bit(f.isMock, MOCK) or bit(f.time != record.time, SEPARATE_TIME) or
            bit(f.horizontalAccuracyMetres != null, ACCURACY) or bit(f.altitude != null, ALTITUDE) or
            bit(f.verticalAccuracyMetres != null, VERTICAL) or bit(f.speedMetresPerSecond != null, SPEED) or
            bit(f.bearingDegreesTrue != null, BEARING) or bit(f.speedAccuracyMetresPerSecond != null, SPEED_ACCURACY) or
            bit(f.bearingAccuracyDegrees != null, BEARING_ACCURACY) or bit(p != null, PROGRESS) or
            bit(p?.profileElevation != null, PROFILE)
        return with(scratch) {
            clear()
            putInt(MAGIC)
            putShort(flags.toShort())
            put(source.toByte())
            put(when (record.projectionStatus) {
                null -> 0
                ProjectionStatus.MATCHED -> 1
                ProjectionStatus.AMBIGUOUS -> 2
                ProjectionStatus.OFF_ROUTE -> 3
                ProjectionStatus.DISCONTINUITY -> 4
                ProjectionStatus.REJECTED_FIX -> 5
            }.toByte())
            putLong(record.sequence)
            putLong(record.time.elapsedNanos)
            putLong(record.time.wallTimeMillis)
            if (flags and SEPARATE_TIME != 0) {
                putLong(f.time.elapsedNanos)
                putLong(f.time.wallTimeMillis)
            }
            number(f.latitude)
            number(f.longitude)
            f.horizontalAccuracyMetres?.let { number(it) }
            f.altitude?.let { height(it) }
            f.verticalAccuracyMetres?.let { number(it) }
            f.speedMetresPerSecond?.let { number(it) }
            f.bearingDegreesTrue?.let { number(it) }
            f.speedAccuracyMetresPerSecond?.let { number(it) }
            f.bearingAccuracyDegrees?.let { number(it) }
            if (p != null) {
                number(p.originalDistanceMetres)
                number(p.sectionTravelledMetres)
                number(p.remainingMetres)
                number(p.crossTrackMetres)
                putInt(p.segmentIndex)
                number(p.segmentFraction)
                number(p.latitude)
                number(p.longitude)
                p.profileElevation?.let { height(it) }
            }
            array().copyOf(position())
        }
    }

    private fun ByteBuffer.number(value: Double) {
        require(value.isFinite())
        putDouble(value)
    }

    private fun ByteBuffer.height(h: Height) {
        number(h.metres)
        put(when (h.datum) {
            HeightDatum.WGS84_ELLIPSOID -> 1
            HeightDatum.MEAN_SEA_LEVEL -> 2
            HeightDatum.NZVD2016 -> 3
            HeightDatum.SOURCE_UNKNOWN -> 4
        }.toByte())
    }

    private fun ByteBuffer.height() = Height(double, when (get().toInt()) {
        1 -> HeightDatum.WGS84_ELLIPSOID
        2 -> HeightDatum.MEAN_SEA_LEVEL
        3 -> HeightDatum.NZVD2016
        4 -> HeightDatum.SOURCE_UNKNOWN
        else -> error("Unknown height datum")
    })

    private fun decode(bytes: ByteArray, size: Int, includeSection: Boolean): SessionRecord {
        if (size >= 4 && bytes[0] == 'B'.code.toByte() && bytes[1] == 'S'.code.toByte()) {
            return SectionFrame.decode(bytes, size, includeSection).also(::remember)
        }
        if (bytes[0] != 'B'.code.toByte()) {
            return SessionCodec.decode(String(bytes, 0, size, Charsets.UTF_8)).also(::remember)
        }
        return with(ByteBuffer.wrap(bytes, 0, size)) {
            check(int == MAGIC && boot.isNotEmpty()) { "Unknown or unanchored position record" }
            val flags = short.toInt()
            fun has(mask: Int) = flags and mask != 0
            fun optional(mask: Int) = if (has(mask)) double else null
            check(flags in 0 until PROFILE * 2 && (!has(PROFILE) || has(PROGRESS)))
            val source = when (get().toInt()) {
                1 -> "gps"
                2 -> "fused"
                3 -> "network"
                else -> error("Unknown position source")
            }
            val status = when (get().toInt()) {
                0 -> null
                1 -> ProjectionStatus.MATCHED
                2 -> ProjectionStatus.AMBIGUOUS
                3 -> ProjectionStatus.OFF_ROUTE
                4 -> ProjectionStatus.DISCONTINUITY
                5 -> ProjectionStatus.REJECTED_FIX
                else -> error("Unknown projection")
            }
            val sequence = long
            val time = ClockReading(boot, long, long)
            val at = if (has(SEPARATE_TIME)) ClockReading(boot, long, long) else time
            val fix = PositionFix(double, double, at, source, has(MOCK), optional(ACCURACY),
                if (has(ALTITUDE)) height() else null, optional(VERTICAL), optional(SPEED),
                optional(BEARING), optional(SPEED_ACCURACY), optional(BEARING_ACCURACY))
            val progress = if (has(PROGRESS)) ProgressCandidate(
                double, double, double, double, int, double, double, double, if (has(PROFILE)) height() else null
            ) else null
            check(!hasRemaining())
            SessionRecord(sequence, RecordKind.FIX, time, session, fix = fix, progress = progress, projectionStatus = status)
        }
    }

    /**
     * Consume verified frames through a single read buffer. Only a physically incomplete tail can
     * be skipped. Return the last valid byte boundary to the caller that owns the writer lock.
     */
    fun read(
        source: InputStream,
        bytes: Long,
        checkActive: () -> Unit = {},
        includeSection: Boolean = true,
        consume: (SessionRecord) -> Unit,
    ): Long {
        val input = DataInputStream(source.buffered(32 * 1024))
        var buffer = ByteArray(2048)
        val crc = CRC32()
        var offset = 0L
        var sequence = 0L
        while (bytes - offset >= 4) {
            if (sequence % 128 == 0L) checkActive()
            val length = input.readInt()
            check(length in 1..SessionJournal.MAX_RECORD_BYTES) { "Invalid journal frame at $offset" }
            if (bytes - offset < length + 8L) break
            if (length > buffer.size) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            crc.reset()
            crc.update(buffer, 0, length)
            check(input.readInt() == crc.value.toInt()) { "Journal checksum mismatch at $offset" }
            val record = decode(buffer, length, includeSection)
            check(record.schemaVersion == 1) { "Unsupported session schema" }
            check(record.sequence == sequence++) { "Journal sequence mismatch" }
            consume(record)
            offset += length + 8
        }
        return offset
    }

    companion object {
        private const val MAGIC = 0x42465831 // BFX1
        private const val MOCK = 1
        private const val SEPARATE_TIME = 2
        private const val ACCURACY = 4
        private const val ALTITUDE = 8
        private const val VERTICAL = 16
        private const val SPEED = 32
        private const val BEARING = 64
        private const val SPEED_ACCURACY = 128
        private const val BEARING_ACCURACY = 256
        private const val PROGRESS = 512
        private const val PROFILE = 1024
        private fun bit(on: Boolean, mask: Int) = if (on) mask else 0
    }
}
