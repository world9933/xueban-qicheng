package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.FocusSession
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.ExpeditionSnapshot
import kotlinx.serialization.Serializable

@Serializable enum class DevicePage { BASE, EXPLORE, STUDY }
@Serializable enum class TaskCompletionStatus { PENDING, APPLIED, ALREADY_COMPLETED, CONFLICT, DELETED }
@Serializable data class TaskCompletionEvent(
    val eventId: String, val sessionId: String, val occurrenceId: String, val taskId: String,
    val taskRevision: Long, val completionVersion: Long, val title: String,
    val status: TaskCompletionStatus = TaskCompletionStatus.PENDING, val message: String = "待连接后确认任务完成",
    val createdAtUtc: Long = 0
)
enum class QueueSyncStatus { PENDING, SYNCED, ERROR }

/** A task may retain a future / removed selection, but new study cannot claim an unowned companion. */
fun resolveStudyCompanionId(snapshot: ExpeditionSnapshot, task: ExpeditionTask?): String? {
    val world = snapshot.v5 ?: return null
    return (task?.companionId ?: world.selectedCompanionId).takeIf { it in world.companions || it in snapshot.v6?.companions.orEmpty() }
}

/** Everything needed to operate the simulated screen, including study controls, lives inside this projection. */
data class DeviceUiState(
    val snapshot: ExpeditionSnapshot, val page: DevicePage, val tasks: List<ExpeditionTask>,
    val phase: DeviceSessionPhase, val session: FocusSession?, val plannedSeconds: Long,
    val selectedOccurrenceId: String?, val lockMode: LockMode, val confirmation: String?,
    val feedback: String?, val queueSyncStatus: QueueSyncStatus, val completion: TaskCompletionEvent?,
    val lowMotion: Boolean, val queueSyncedAt: Long?,
    val lockFlow: LockFlowState = LockFlowState(), val sensors: LockSensorSample = LockSensorSample(),
    val sensorCapabilities: LockSensorCapabilities = LockSensorCapabilities(),
    val receipts: List<FocusVoyageReceipt> = emptyList()
) {
    /** Start preview only; active and historical sessions must display their already frozen companionId. */
    val selectedStudyCompanionId: String? get() = resolveStudyCompanionId(snapshot,
        tasks.firstOrNull { it.occurrenceId == selectedOccurrenceId })
}
