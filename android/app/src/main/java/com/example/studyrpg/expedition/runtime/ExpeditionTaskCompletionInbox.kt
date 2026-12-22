package com.example.studyrpg.expedition.runtime

import androidx.room.withTransaction
import com.example.studyrpg.core.database.MetadataEntity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.model.FocusSession
import kotlinx.serialization.encodeToString

/** Completion acknowledgement changes task state only. It never calls a reward or focus-credit engine. */
class ExpeditionTaskCompletionInbox(private val db: StudyDatabase, private val now: () -> Long = System::currentTimeMillis) {
    suspend fun accept(event: TaskCompletionEvent): TaskCompletionEvent = db.withTransaction {
        val dao = db.dao()
        val key = "expedition.task-completion.${event.eventId}"
        dao.meta(key)?.let { raw ->
            val receipt = expeditionJson.decodeFromString<TaskCompletionEvent>(raw)
            require(receipt.copy(status = event.status, message = event.message) == event) { "任务完成事件身份冲突" }
            return@withTransaction receipt
        }
        require(event.status == TaskCompletionStatus.PENDING)
        val session = requireNotNull(dao.session(event.sessionId)) { "学习记录尚未同步，完成确认等待重试" }
        require(session.nodeId == event.taskId && session.occurrenceId == event.occurrenceId) { "任务完成事件不属于此学习记录" }
        val frozen = expeditionJson.decodeFromString<FocusSession>(session.payload)
        require(frozen.settled && frozen.taskRevision == event.taskRevision) { "学习尚未结算或任务来源不匹配" }
        val node = dao.node(event.taskId)
        val occurrence = dao.occurrence(event.occurrenceId)
        val result = when {
            node == null || occurrence == null || node.deletedAt != null || occurrence.deletedAt != null ->
                event.copy(status = TaskCompletionStatus.DELETED, message = "任务已删除，学习记录和航能已保留；可在 App 处理任务")
            node.revision != event.taskRevision || occurrence.nodeId != event.taskId || dao.nodes().any { it.parentId == event.taskId && it.deletedAt == null } ->
                event.copy(status = TaskCompletionStatus.CONFLICT, message = "任务已修改，学习记录和航能已保留；请在 App 核对完成状态")
            occurrence.status == "COMPLETED" && occurrence.completionVersion == event.completionVersion + 1 ->
                event.copy(status = TaskCompletionStatus.ALREADY_COMPLETED, message = "此任务已完成，学习记录已保留")
            occurrence.completionVersion != event.completionVersion ->
                event.copy(status = TaskCompletionStatus.CONFLICT, message = "任务完成状态已变化，请在 App 核对；学习记录已保留")
            else -> {
                dao.putOccurrence(occurrence.copy(status = "COMPLETED", completedAt = now(),
                    completionVersion = occurrence.completionVersion + 1, rewardState = "NONE", hasHistory = true))
                dao.removeQueue(occurrence.id)
                val revision = Math.addExact(dao.meta("taskRevision")?.toLongOrNull() ?: 0, 1)
                dao.putMeta(MetadataEntity("taskRevision", revision.toString()))
                event.copy(status = TaskCompletionStatus.APPLIED, message = "任务已完成并同步；航能只来自有效学习时间")
            }
        }
        // The receipt and task change share one Room transaction, including on reconnect after a lost acknowledgement.
        dao.putMeta(MetadataEntity(key, expeditionJson.encodeToString(result)))
        result
    }
}
