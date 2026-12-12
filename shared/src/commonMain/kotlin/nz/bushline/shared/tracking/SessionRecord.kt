package nz.bushline.shared.tracking

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class SessionState { ACTIVE, PAUSED, STOPPED }
@Serializable
enum class GapReason { PAUSED, PROCESS_RESTART, REBOOT, LOST_FIX, REJECTED_FIX, PROVIDER_DISABLED, PERMISSION_LOST, USER_REANCHOR, POSITION_JUMP }
@Serializable
enum class RecordKind { START, FIX, GAP, PAUSE, RESUME, STOP }

@Serializable
data class SessionRecord(
    val sequence: Long,
    val kind: RecordKind,
    val time: ClockReading,
    val sessionId: String,
    val section: SectionDefinition? = null,
    val fixPolicy: FixPolicy? = null,
    val progressPolicy: ProgressPolicy? = null,
    val fix: PositionFix? = null,
    val progress: ProgressCandidate? = null,
    val projectionStatus: ProjectionStatus? = null,
    val gap: GapReason? = null,
    val schemaVersion: Int = 1,
)

object SessionCodec {
    private val json = Json { encodeDefaults = true }
    fun encode(record: SessionRecord): String = json.encodeToString(record)
    fun decode(value: String): SessionRecord = json.decodeFromString(value)
}
