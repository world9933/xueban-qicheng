package com.example.studyrpg.core.protocol

import com.example.studyrpg.core.model.ClockQuality
import com.example.studyrpg.feature.tasks.DeviceTaskSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable data class EmptyPayload(val reserved: String? = null)
@Serializable data class TimeSyncPayload(val utcMillis: Long, val timezone: String)
@Serializable data class TimeSyncResult(val utcMillis: Long, val timezone: String, val accepted: Boolean)
@Serializable data class FocusClientCapabilities(val taskCompletionRequests: Boolean)

@Serializable data class FocusGetTaskCompletionsPayload(val maxItems: Int, val maxBytes: Int)
@Serializable data class FocusTaskCompletionRequest(
    val schemaVersion: Int,
    val eventId: String,
    val deviceId: String,
    val worldId: String,
    val worldEpoch: Long,
    val taskId: String,
    val occurrenceId: String,
    val taskRevision: Long,
    val completionVersion: Long,
    val createdAtUtc: Long?,
    val clockQuality: ClockQuality,
    val bootId: String,
)
@Serializable data class FocusTaskCompletionsPage(
    val items: List<FocusTaskCompletionRequest>,
    val more: Boolean,
)
@Serializable enum class FocusTaskCompletionStatus { APPLIED, ALREADY_COMPLETED, CONFLICT, DELETED }
@Serializable data class FocusTaskCompletionReceipt(
    val eventId: String,
    val status: FocusTaskCompletionStatus,
    val message: String,
)
@Serializable data class FocusAckTaskCompletionsPayload(val receipts: List<FocusTaskCompletionReceipt>)
@Serializable data class FocusTaskCompletionsAckResult(val acknowledgedIds: List<String>)

@Serializable data class FocusTaskQueueStagePayload(
    val taskRevision: Long,
    val partIndex: Int,
    val partCount: Int,
    val items: List<DeviceTaskSummary>
)
@Serializable data class FocusTaskQueueStageResult(
    val taskRevision: Long,
    val partIndex: Int,
    val partCount: Int,
    val stagedItemCount: Int
)
@Serializable data class FocusTaskQueueCommitPayload(
    val taskRevision: Long,
    val partCount: Int,
    val itemCount: Int,
    val sha256: String
)
@Serializable data class FocusTaskQueueCommitResult(
    val taskRevision: Long,
    val itemCount: Int,
    val sha256: String,
    val applied: Boolean,
    val deferred: Boolean
)

@Serializable enum class FocusAccessoryUiState { SETUP, TASK_PICKER, FOCUSING, RESULT }
@Serializable enum class FocusAccessoryMode { FREE, TIMED }
@Serializable data class FocusAccessoryTaskRef(
    val occurrenceId: String,
    val taskId: String,
    val title: String,
    val listName: String,
    val plannedMinutes: Int
)
@Serializable data class FocusAccessorySessionState(
    val state: FocusAccessoryUiState,
    val mode: FocusAccessoryMode,
    val task: FocusAccessoryTaskRef? = null,
    val plannedSeconds: Long,
    val effectiveSeconds: Long,
    val remainingSeconds: Long,
    val relayOn: Boolean
)

@Serializable data class FocusGetEventsPayload(
    val afterSeq: Long,
    val maxBytes: Int,
    val maxItems: Int = 20,
    val throughSeq: Long
)
@Serializable data class FocusAckEventsPayload(val throughSeq: Long)
@Serializable data class FocusAckResult(
    val throughSeq: Long,
    val firstAvailableEventSeq: Long,
    val pendingCount: Int
)
@Serializable data class FocusProtocolError(
    val code: String,
    val detail: String,
    val retryable: Boolean
)

data class FocusAccessoryMessageMapping(
    val requestType: String,
    val responseType: String,
    val requestPayload: String,
    val responsePayload: String,
)

enum class FocusMessageIdOutcome { RETRY, MESSAGE_ID_CONFLICT }

object FocusAccessoryProtocol {
    const val WORLD_MODE = "FOCUS_V1"
    const val MAX_QUEUE_ITEMS = 50
    const val MAX_CANONICAL_JSON_BYTES = 32_768

    val messageMappings = listOf(
        FocusAccessoryMessageMapping("HELLO", "HELLO_RESULT", "{}", "DeviceHello"),
        FocusAccessoryMessageMapping("SET_CLIENT_CAPABILITIES", "CLIENT_CAPABILITIES_RESULT", "FocusClientCapabilities", "FocusClientCapabilities"),
        FocusAccessoryMessageMapping("TIME_SYNC", "TIME_SYNC_RESULT", "TimeSyncPayload", "TimeSyncResult"),
        FocusAccessoryMessageMapping("TASK_QUEUE_STAGE", "TASK_QUEUE_STAGE_RESULT", "FocusTaskQueueStagePayload", "FocusTaskQueueStageResult"),
        FocusAccessoryMessageMapping("TASK_QUEUE_COMMIT", "TASK_QUEUE_COMMIT_RESULT", "FocusTaskQueueCommitPayload", "FocusTaskQueueCommitResult"),
        FocusAccessoryMessageMapping("GET_SESSION_STATE", "SESSION_STATE", "{}", "FocusAccessorySessionState"),
        FocusAccessoryMessageMapping("GET_EVENTS", "EVENTS_PAGE", "FocusGetEventsPayload", "DeviceEventPage"),
        FocusAccessoryMessageMapping("ACK_EVENTS", "ACK_RESULT", "FocusAckEventsPayload", "FocusAckResult"),
        FocusAccessoryMessageMapping("GET_TASK_COMPLETIONS", "TASK_COMPLETIONS_PAGE", "FocusGetTaskCompletionsPayload", "FocusTaskCompletionsPage"),
        FocusAccessoryMessageMapping("ACK_TASK_COMPLETIONS", "TASK_COMPLETIONS_ACK_RESULT", "FocusAckTaskCompletionsPayload", "FocusTaskCompletionsAckResult"),
    )

    fun emptyPayload(): JsonObject = buildJsonObject { }

    fun decodeEmptyPayload(payload: JsonObject): EmptyPayload =
        StudyPalProtocol.json.decodeFromJsonElement(payload)

    fun canonicalTaskQueue(items: List<DeviceTaskSummary>): ByteArray =
        StudyPalProtocol.json.encodeToString(items).toByteArray(StandardCharsets.UTF_8)

    fun queueSha256(items: List<DeviceTaskSummary>): String = ProtocolPages.digest(canonicalTaskQueue(items))

    fun validateTaskQueue(items: List<DeviceTaskSummary>) {
        if (items.size > MAX_QUEUE_ITEMS) throw ProtocolException("TASK_QUEUE_TOO_LARGE")
        requireCanonicalJsonSize(canonicalTaskQueue(items))
    }

    fun requireCanonicalJsonSize(bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > MAX_CANONICAL_JSON_BYTES) {
            throw ProtocolException("MESSAGE_TOO_LARGE")
        }
    }

    fun messageIdOutcome(existing: ProtocolEnvelope, incoming: ProtocolEnvelope): FocusMessageIdOutcome {
        require(existing.messageId == incoming.messageId) { "MESSAGE_ID_NOT_SHARED" }
        val sameContent = existing.copy(messageId = "") == incoming.copy(messageId = "")
        return if (sameContent) FocusMessageIdOutcome.RETRY else FocusMessageIdOutcome.MESSAGE_ID_CONFLICT
    }

    fun validateAck(throughSeq: Long, firstAvailableEventSeq: Long, lastEventSeq: Long) {
        if (throughSeq < firstAvailableEventSeq - 1 || throughSeq > lastEventSeq) {
            throw ProtocolException("ACK_OUT_OF_RANGE")
        }
    }

    fun validateGetTaskCompletions(payload: FocusGetTaskCompletionsPayload) {
        if (payload.maxItems !in 1..10 || payload.maxBytes !in 1..StudyPalProtocol.MAX_MESSAGE_BYTES) {
            throw ProtocolException("INVALID_TASK_COMPLETION_REQUEST")
        }
    }

    fun validateTaskCompletion(identity: DeviceIdentity, request: FocusTaskCompletionRequest) {
        val safeInteger = 9_007_199_254_740_991L
        val validClock = when (request.clockQuality) {
            ClockQuality.SYNCED -> request.createdAtUtc != null && request.createdAtUtc in 1..safeInteger
            ClockQuality.UNKNOWN -> request.createdAtUtc == null
            ClockQuality.ESTIMATED -> false
        }
        if (request.schemaVersion != 1 || !uuid(request.eventId) || !uuid(request.bootId) ||
            request.deviceId != identity.deviceId || request.worldId != identity.worldId ||
            request.worldEpoch != identity.worldEpoch || request.worldEpoch !in 1..safeInteger ||
            !identifier(request.taskId) ||
            !identifier(request.occurrenceId) || request.taskRevision !in 0..safeInteger ||
            request.completionVersion !in 0..safeInteger || !validClock) {
            throw ProtocolException("INVALID_TASK_COMPLETION_REQUEST")
        }
    }

    fun validateTaskCompletionsPage(identity: DeviceIdentity, page: FocusTaskCompletionsPage) {
        if (page.items.size > 10 || (page.more && page.items.isEmpty()) ||
            page.items.map { it.eventId }.distinct().size != page.items.size) {
            throw ProtocolException("INVALID_TASK_COMPLETION_REQUEST")
        }
        page.items.forEach { validateTaskCompletion(identity, it) }
    }

    fun validateTaskCompletionReceipts(receipts: List<FocusTaskCompletionReceipt>) {
        if (receipts.size !in 1..10 || receipts.map { it.eventId }.distinct().size != receipts.size ||
            receipts.any { !uuid(it.eventId) || it.message.isBlank() ||
                it.message.toByteArray(Charsets.UTF_8).size !in 1..191 }) {
            throw ProtocolException("INVALID_TASK_COMPLETION_ACK")
        }
    }

    fun validateTaskCompletionAck(expectedIds: List<String>, result: FocusTaskCompletionsAckResult) {
        if (expectedIds != result.acknowledgedIds || result.acknowledgedIds.any { !uuid(it) }) {
            throw ProtocolException("TASK_COMPLETION_ACK_MISMATCH")
        }
    }

    private fun identifier(value: String) = value.length in 1..79 && value.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == ':' || it == '.'
    }

    private fun uuid(value: String): Boolean = value.length == 36 && runCatching {
        UUID.fromString(value).toString().equals(value, ignoreCase = true)
    }.getOrDefault(false)
}
