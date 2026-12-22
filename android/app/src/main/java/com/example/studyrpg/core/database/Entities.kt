package com.example.studyrpg.core.database

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable @Entity(tableName = "task_lists")
data class TaskListEntity(@PrimaryKey val id: String, val name: String, val color: Long = 0xFF67958A, val sortOrder: Long = 0, val deletedAt: Long? = null)

@Serializable @Entity(tableName = "task_nodes", indices = [Index("listId"), Index("parentId"), Index("deletedAt"), Index("planDate")], foreignKeys = [
    ForeignKey(entity=TaskListEntity::class,parentColumns=["id"],childColumns=["listId"],deferred=true),
    ForeignKey(entity=TaskNodeEntity::class,parentColumns=["id"],childColumns=["parentId"],deferred=true),
])
data class TaskNodeEntity(
    @PrimaryKey val id: String, val listId: String, val parentId: String? = null,
    val title: String, val note: String = "", val priority: Int = 0,
    val planDate: String? = null, val dueDate: String? = null, val sortOrder: Long = 0,
    val revision: Long = 0, val createdAt: Long = 0, val deletedAt: Long? = null,
    val deletionBatch: String? = null,
    @ColumnInfo(defaultValue = "0") val lockRequired: Boolean = false,
    val projectId: String? = null, val companionId: String? = null,
    @ColumnInfo(defaultValue = "1") val sendToDevice: Boolean = true,
    val voyageGoalId: String? = null,
    @ColumnInfo(defaultValue = "25") val plannedMinutes: Int = 25,
)

@Serializable @Entity(tableName = "recurrence_templates", indices = [Index(value = ["nodeId", "ruleVersion"], unique = true)], foreignKeys = [
    ForeignKey(entity=TaskNodeEntity::class,parentColumns=["id"],childColumns=["nodeId"],deferred=true),
])
data class RecurrenceTemplateEntity(
    @PrimaryKey val id: String, val nodeId: String, val ruleVersion: Int,
    val frequency: String, val weekdays: String = "", val startDate: String,
    val endDate: String? = null, val effectiveFrom: String, val effectiveUntil: String? = null,
    val timezone: String = "Asia/Shanghai", val enabled: Boolean = true,
)

@Serializable @Entity(tableName = "task_occurrences", indices = [Index("nodeId"), Index(value = ["nodeId", "scheduledDate"], unique = true)], foreignKeys = [
    ForeignKey(entity=TaskNodeEntity::class,parentColumns=["id"],childColumns=["nodeId"],deferred=true),
])
data class TaskOccurrenceEntity(
    @PrimaryKey val id: String, val nodeId: String, val templateId: String? = null,
    val templateVersion: Int? = null, val scheduledDate: String? = null,
    val status: String = "OPEN", val completedAt: Long? = null, val completionVersion: Long = 0,
    val rewardState: String = "NONE", val titleSnapshot: String, val noteSnapshot: String = "",
    val listNameSnapshot: String, val ancestorPathSnapshot: String = "",
    val deletedAt: Long? = null, val syncedAt: Long? = null, val hasHistory: Boolean = false,
)

@Serializable @Entity(tableName = "task_drafts")
data class TaskDraftEntity(@PrimaryKey val id: String, val nodeId: String? = null, val originalRevision: Long? = null, val payload: String, val updatedAt: Long)

@Serializable @Entity(tableName = "queued_tasks", foreignKeys = [
    ForeignKey(entity=TaskOccurrenceEntity::class,parentColumns=["id"],childColumns=["occurrenceId"],onDelete=ForeignKey.CASCADE,deferred=true),
])
data class QueuedTaskEntity(@PrimaryKey val occurrenceId: String, val sortOrder: Long)

@Serializable @Entity(tableName = "metadata")
data class MetadataEntity(@PrimaryKey val key: String, val value: String)

@Serializable @Entity(tableName = "device_bindings", indices = [Index(value = ["worldId", "worldEpoch"], unique = true)])
data class DeviceBindingEntity(@PrimaryKey val stableDeviceId: String, val worldId: String, val worldEpoch: Long, val controllerId: String, val protocolMajor: Int = 1, val capabilities: String = "{}", val lastSyncAt: Long? = null)

@Serializable @Entity(tableName = "focus_sessions", indices = [Index("worldId"), Index("occurrenceId"), Index("nodeId")])
data class FocusSessionEntity(@PrimaryKey val sessionId: String, val deviceId: String, val worldId: String, val worldEpoch: Long, val nodeId: String? = null, val occurrenceId: String? = null, val titleSnapshot: String = "自由专注", val listNameSnapshot: String = "", val ancestorPathSnapshot: String = "", val effectiveSeconds: Long, val worldRevision: Long, val payload: String)

@Serializable @Entity(tableName = "focus_segments", indices = [Index(value = ["sessionId", "sequence"], unique = true), Index("localDate")], foreignKeys = [
    ForeignKey(entity=FocusSessionEntity::class,parentColumns=["sessionId"],childColumns=["sessionId"],deferred=true),
])
data class FocusSegmentEntity(@PrimaryKey val segmentId: String, val sessionId: String, val sequence: Int, val effectiveSeconds: Long, val localDate: String? = null, val startedAtUtc: Long? = null, val endedAtUtc: Long? = null, val payload: String = "{}")

@Serializable @Entity(tableName = "device_events", indices = [Index(value = ["worldId", "worldEpoch", "eventSeq"], unique = true)])
data class DeviceEventEntity(@PrimaryKey val eventId: String, val worldId: String, val worldEpoch: Long, val eventSeq: Long, val worldRevision: Long, val kind: String, val sessionId: String? = null, val payload: String)

/** Complete authoritative state, including inventory, placement and achievements, serialized atomically. */
@Serializable @Entity(tableName = "world_snapshots", primaryKeys = ["worldId", "worldEpoch"])
data class WorldSnapshotEntity(val worldId: String, val worldEpoch: Long, val revision: Long, val lastEventSeq: Long, val rulesVersion: Int = 1, val contentVersion: Int = 1, val assetVersion: Int = 1, val simulation: Boolean = false, val payload: String)

@Serializable @Entity(tableName = "completion_awards")
data class CompletionAwardEntity(@PrimaryKey val occurrenceId: String, val completionVersion: Long, val sourceDate: String, val eventId: String)

@Serializable @Entity(tableName = "outbox_commands", indices = [Index(value = ["controllerId", "commandSeq"], unique = true), Index("state")])
data class OutboxCommandEntity(@PrimaryKey val commandId: String, val controllerId: String, val worldId: String, val worldEpoch: Long, val commandSeq: Long, val requestRevision: Long, val payload: String, val state: String = "QUEUED", val result: String? = null, val createdAt: Long = 0)

@Serializable @Entity(tableName = "pending_previews")
data class PendingPreviewEntity(@PrimaryKey val id: String, val worldId: String, val kind: String, val originalRevision: Long, val payload: String, val updatedAt: Long)

@Serializable @Entity(tableName = "sync_cursors", primaryKeys = ["worldId", "worldEpoch"])
data class SyncCursorEntity(val worldId: String, val worldEpoch: Long, val contiguousEventSeq: Long = 0, val snapshotRevision: Long = 0, val taskRevision: Long = 0, val historyIncomplete: Boolean = false)
