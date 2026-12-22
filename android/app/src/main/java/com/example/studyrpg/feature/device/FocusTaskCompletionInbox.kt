package com.example.studyrpg.feature.device

import androidx.room.withTransaction
import com.example.studyrpg.core.database.MetadataEntity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.database.TaskOccurrenceEntity
import com.example.studyrpg.core.protocol.DeviceIdentity
import com.example.studyrpg.core.protocol.FocusAccessoryProtocol
import com.example.studyrpg.core.protocol.FocusTaskCompletionReceipt
import com.example.studyrpg.core.protocol.FocusTaskCompletionRequest
import com.example.studyrpg.core.protocol.FocusTaskCompletionStatus
import com.example.studyrpg.core.protocol.ProtocolException
import com.example.studyrpg.core.protocol.StudyPalProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class FocusTaskCompletionRecord(
    val schemaVersion: Int = 1,
    val request: FocusTaskCompletionRequest,
    val receipt: FocusTaskCompletionReceipt,
)

internal data class FocusTaskCompletionDecision(
    val receipt: FocusTaskCompletionReceipt,
    val updatedOccurrence: TaskOccurrenceEntity? = null,
)

internal object FocusTaskCompletionRules {
    fun replay(record: FocusTaskCompletionRecord, request: FocusTaskCompletionRequest): FocusTaskCompletionReceipt {
        if (record.schemaVersion != 1) throw ProtocolException("INVALID_TASK_COMPLETION_RECEIPT")
        if (record.request != request) throw ProtocolException("TASK_COMPLETION_ID_CONFLICT")
        return record.receipt
    }

    fun decide(request: FocusTaskCompletionRequest, node: TaskNodeEntity?, occurrence: TaskOccurrenceEntity?,
        hasActiveChildren: Boolean, completedAt: Long): FocusTaskCompletionDecision {
        fun receipt(status: FocusTaskCompletionStatus, message: String) =
            FocusTaskCompletionReceipt(request.eventId, status, message)
        return when {
            node == null || occurrence == null || node.deletedAt != null || occurrence.deletedAt != null ->
                FocusTaskCompletionDecision(receipt(FocusTaskCompletionStatus.DELETED, "任务已删除，请在 App 核对"))

            occurrence.nodeId != request.taskId || node.revision != request.taskRevision || hasActiveChildren ->
                FocusTaskCompletionDecision(receipt(FocusTaskCompletionStatus.CONFLICT, "任务已修改，请在 App 核对"))

            occurrence.status == "COMPLETED" &&
                occurrence.completionVersion == Math.addExact(request.completionVersion, 1L) ->
                FocusTaskCompletionDecision(receipt(FocusTaskCompletionStatus.ALREADY_COMPLETED, "任务此前已在 App 完成"))

            occurrence.status != "OPEN" || occurrence.completionVersion != request.completionVersion ->
                FocusTaskCompletionDecision(receipt(FocusTaskCompletionStatus.CONFLICT, "任务已重开或完成状态已变化"))

            else -> FocusTaskCompletionDecision(
                receipt(FocusTaskCompletionStatus.APPLIED, "任务已完成并同步"),
                occurrence.copy(
                    status = "COMPLETED",
                    completedAt = completedAt,
                    completionVersion = Math.addExact(occurrence.completionVersion, 1L),
                    rewardState = if (occurrence.rewardState == "AWARDED") "AWARDED" else "NONE",
                    hasHistory = occurrence.hasHistory,
                ),
            )
        }
    }
}

/** A task completion is independent from study history and never invokes a reward or credit engine. */
class FocusTaskCompletionInbox(
    private val db: StudyDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val json: Json = StudyPalProtocol.json,
) {
    suspend fun accept(identity: DeviceIdentity, request: FocusTaskCompletionRequest): FocusTaskCompletionReceipt {
        FocusAccessoryProtocol.validateTaskCompletion(identity, request)
        return db.withTransaction {
            val dao = db.dao()
            val binding = dao.bindings().singleOrNull() ?: throw ProtocolException("FOCUS_NOT_BOUND")
            if (binding.stableDeviceId != identity.deviceId || binding.worldId != identity.worldId ||
                binding.worldEpoch != identity.worldEpoch) {
                throw ProtocolException("IDENTITY_MISMATCH")
            }

            val key = "$RECEIPT_KEY_PREFIX${request.eventId}"
            dao.meta(key)?.let { raw ->
                val record = runCatching { json.decodeFromString<FocusTaskCompletionRecord>(raw) }
                    .getOrElse { throw ProtocolException("INVALID_TASK_COMPLETION_RECEIPT", cause = it) }
                return@withTransaction FocusTaskCompletionRules.replay(record, request)
            }

            val node = dao.node(request.taskId)
            val occurrence = dao.occurrence(request.occurrenceId)
            val decision = FocusTaskCompletionRules.decide(request, node, occurrence,
                hasActiveChildren = dao.nodes().any { it.parentId == request.taskId && it.deletedAt == null },
                completedAt = now())
            decision.updatedOccurrence?.let { updated ->
                dao.putOccurrence(updated)
                dao.removeQueue(updated.id)
                val rawRevision = dao.meta("taskRevision")
                val revision = rawRevision?.toLongOrNull()
                    ?: if (rawRevision == null) 0L else throw ProtocolException("INVALID_TASK_REVISION")
                if (revision < 0) throw ProtocolException("INVALID_TASK_REVISION")
                dao.putMeta(MetadataEntity("taskRevision", Math.addExact(revision, 1L).toString()))
            }
            dao.putMeta(MetadataEntity(key, json.encodeToString(
                FocusTaskCompletionRecord(request = request, receipt = decision.receipt))))
            decision.receipt
        }
    }

    private companion object {
        const val RECEIPT_KEY_PREFIX = "focus.task-completion.v1."
    }
}
