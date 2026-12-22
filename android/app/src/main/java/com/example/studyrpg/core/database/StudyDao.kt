package com.example.studyrpg.core.database

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface StudyDao {
    @Query("SELECT * FROM task_lists ORDER BY sortOrder") fun observeLists(): Flow<List<TaskListEntity>>
    @Query("SELECT * FROM task_nodes ORDER BY priority DESC, sortOrder, createdAt") fun observeNodes(): Flow<List<TaskNodeEntity>>
    @Query("SELECT * FROM task_occurrences") fun observeOccurrences(): Flow<List<TaskOccurrenceEntity>>
    @Query("SELECT * FROM recurrence_templates") fun observeTemplates(): Flow<List<RecurrenceTemplateEntity>>
    @Query("SELECT * FROM queued_tasks ORDER BY sortOrder") fun observeQueue(): Flow<List<QueuedTaskEntity>>
    @Query("SELECT * FROM task_drafts WHERE id=:id") fun observeDraft(id: String): Flow<TaskDraftEntity?>
    @Query("SELECT * FROM world_snapshots") fun observeWorlds(): Flow<List<WorldSnapshotEntity>>
    @Query("SELECT * FROM focus_sessions ORDER BY rowid DESC") fun observeSessions(): Flow<List<FocusSessionEntity>>
    @Query("SELECT * FROM focus_sessions ORDER BY rowid DESC LIMIT :limit") fun observeRecentSessions(limit:Int): Flow<List<FocusSessionEntity>>
    @Query("SELECT * FROM focus_sessions WHERE sessionId=:id") fun observeSession(id:String): Flow<FocusSessionEntity?>
    @Query("SELECT nodeId,SUM(effectiveSeconds) AS seconds FROM focus_sessions GROUP BY nodeId") fun observeTaskEffort(): Flow<List<TaskEffort>>
    @Query("SELECT localDate AS date,SUM(effectiveSeconds) AS seconds FROM focus_segments WHERE localDate IS NOT NULL AND (:start IS NULL OR (localDate>=:start AND localDate<=:end)) GROUP BY localDate ORDER BY localDate DESC")
    fun observeDayEffort(start:String?,end:String):Flow<List<DayEffort>>
    @Query("SELECT CASE WHEN s.nodeId IS NULL THEN '自由专注' WHEN s.listNameSnapshot='' THEN '未分类任务' ELSE s.listNameSnapshot END AS label,SUM(g.effectiveSeconds) AS seconds FROM focus_sessions s JOIN focus_segments g ON s.sessionId=g.sessionId WHERE g.localDate IS NOT NULL AND (:start IS NULL OR (g.localDate>=:start AND g.localDate<=:end)) GROUP BY label ORDER BY seconds DESC")
    fun observeListEffort(start:String?,end:String):Flow<List<NamedEffort>>
    @Query("SELECT COALESCE(SUM(MAX(s.effectiveSeconds-(SELECT COALESCE(SUM(g.effectiveSeconds),0) FROM focus_segments g WHERE g.sessionId=s.sessionId AND g.localDate IS NOT NULL),0)),0) FROM focus_sessions s")
    fun observeUnknownEffort():Flow<Long>
    @Query("SELECT s.* FROM focus_sessions s WHERE :start IS NULL OR EXISTS(SELECT 1 FROM focus_segments g WHERE g.sessionId=s.sessionId AND g.localDate>=:start AND g.localDate<=:end) ORDER BY (SELECT MAX(COALESCE(g.endedAtUtc,g.startedAtUtc,0)) FROM focus_segments g WHERE g.sessionId=s.sessionId) DESC,s.rowid DESC LIMIT :limit OFFSET :offset")
    fun observeSessionPage(start:String?,end:String,limit:Int,offset:Int):Flow<List<FocusSessionEntity>>
    @Query("SELECT COUNT(*) FROM focus_sessions s WHERE :start IS NULL OR EXISTS(SELECT 1 FROM focus_segments g WHERE g.sessionId=s.sessionId AND g.localDate>=:start AND g.localDate<=:end)")
    fun observeSessionCount(start:String?,end:String):Flow<Long>
    @Query("SELECT sessionId,SUM(effectiveSeconds) AS seconds FROM focus_segments WHERE sessionId IN (:ids) AND (:start IS NULL OR (localDate>=:start AND localDate<=:end)) GROUP BY sessionId")
    fun observePageSessionEffort(ids:List<String>,start:String?,end:String):Flow<List<SessionEffort>>
    @Query("SELECT * FROM focus_segments ORDER BY localDate DESC, sequence") fun observeSegments(): Flow<List<FocusSegmentEntity>>
    @Query("SELECT * FROM outbox_commands ORDER BY commandSeq") fun observeOutbox(): Flow<List<OutboxCommandEntity>>
    @Query("SELECT * FROM pending_previews") fun observePreviews(): Flow<List<PendingPreviewEntity>>
    @Query("SELECT * FROM device_bindings") fun observeBindings(): Flow<List<DeviceBindingEntity>>
    @Query("SELECT * FROM sync_cursors") fun observeCursors(): Flow<List<SyncCursorEntity>>
    @Query("SELECT * FROM device_events WHERE worldId=:worldId AND worldEpoch=:epoch ORDER BY eventSeq DESC LIMIT :limit OFFSET :offset")
    fun observeGrowthEvents(worldId: String, epoch: Long, limit: Int, offset: Int): Flow<List<DeviceEventEntity>>
    @Query("SELECT * FROM task_lists") suspend fun lists(): List<TaskListEntity>
    @Query("SELECT * FROM task_nodes") suspend fun nodes(): List<TaskNodeEntity>
    @Query("SELECT * FROM task_occurrences") suspend fun occurrences(): List<TaskOccurrenceEntity>
    @Query("SELECT * FROM recurrence_templates") suspend fun templates(): List<RecurrenceTemplateEntity>
    @Query("SELECT * FROM queued_tasks ORDER BY sortOrder") suspend fun queue(): List<QueuedTaskEntity>
    @Query("SELECT * FROM task_drafts") suspend fun drafts(): List<TaskDraftEntity>
    @Query("SELECT * FROM metadata") suspend fun metadata(): List<MetadataEntity>
    @Query("SELECT value FROM metadata WHERE `key`=:key") suspend fun meta(key: String): String?
    @Query("SELECT value FROM metadata WHERE `key`=:key") fun observeMeta(key: String): Flow<String?>
    @Query("SELECT * FROM device_bindings") suspend fun bindings(): List<DeviceBindingEntity>
    @Query("SELECT * FROM focus_sessions") suspend fun sessions(): List<FocusSessionEntity>
    @Query("SELECT * FROM focus_segments") suspend fun segments(): List<FocusSegmentEntity>
    @Query("SELECT * FROM device_events") suspend fun events(): List<DeviceEventEntity>
    @Query("SELECT * FROM world_snapshots") suspend fun worlds(): List<WorldSnapshotEntity>
    @Query("SELECT * FROM completion_awards") suspend fun awards(): List<CompletionAwardEntity>
    @Query("SELECT * FROM outbox_commands ORDER BY commandSeq") suspend fun outbox(): List<OutboxCommandEntity>
    @Query("SELECT * FROM pending_previews") suspend fun previews(): List<PendingPreviewEntity>
    @Query("SELECT * FROM sync_cursors") suspend fun cursors(): List<SyncCursorEntity>
    @Query("SELECT * FROM task_nodes WHERE id=:id") suspend fun node(id: String): TaskNodeEntity?
    @Query("SELECT * FROM task_occurrences WHERE id=:id") suspend fun occurrence(id: String): TaskOccurrenceEntity?
    @Query("SELECT * FROM world_snapshots WHERE worldId=:worldId AND worldEpoch=:epoch") suspend fun world(worldId: String, epoch: Long): WorldSnapshotEntity?
    @Query("SELECT * FROM sync_cursors WHERE worldId=:worldId AND worldEpoch=:epoch") suspend fun cursor(worldId: String, epoch: Long): SyncCursorEntity?
    @Query("SELECT * FROM device_events WHERE eventId=:id") suspend fun event(id: String): DeviceEventEntity?
    @Query("SELECT * FROM device_events WHERE worldId=:worldId AND worldEpoch=:epoch AND eventSeq=:seq") suspend fun eventAt(worldId: String, epoch: Long, seq: Long): DeviceEventEntity?
    @Query("SELECT * FROM focus_sessions WHERE sessionId=:id") suspend fun session(id: String): FocusSessionEntity?
    @Query("SELECT * FROM focus_segments WHERE segmentId=:id") suspend fun segment(id: String): FocusSegmentEntity?
    @Query("SELECT * FROM outbox_commands WHERE commandId=:id") suspend fun command(id: String): OutboxCommandEntity?
    @Upsert suspend fun putList(value: TaskListEntity)
    @Upsert suspend fun putNode(value: TaskNodeEntity)
    @Upsert suspend fun putOccurrence(value: TaskOccurrenceEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertOccurrence(value: TaskOccurrenceEntity): Long
    @Upsert suspend fun putTemplate(value: RecurrenceTemplateEntity)
    @Upsert suspend fun putDraft(value: TaskDraftEntity)
    @Upsert suspend fun putQueue(value: QueuedTaskEntity)
    @Upsert suspend fun putMeta(value: MetadataEntity)
    @Upsert suspend fun putBinding(value: DeviceBindingEntity)
    @Query("DELETE FROM device_bindings WHERE stableDeviceId=:deviceId") suspend fun removeBinding(deviceId: String)
    @Upsert suspend fun putSession(value: FocusSessionEntity)
    @Upsert suspend fun putSegment(value: FocusSegmentEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertEvent(value: DeviceEventEntity)
    @Upsert suspend fun putWorld(value: WorldSnapshotEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertAward(value: CompletionAwardEntity)
    @Query("SELECT * FROM completion_awards WHERE occurrenceId=:id") suspend fun award(id: String): CompletionAwardEntity?
    @Upsert suspend fun putCommand(value: OutboxCommandEntity)
    @Upsert suspend fun putPreview(value: PendingPreviewEntity)
    @Upsert suspend fun putCursor(value: SyncCursorEntity)
    @Query("DELETE FROM queued_tasks WHERE occurrenceId=:id") suspend fun removeQueue(id: String)
    @Query("DELETE FROM task_drafts WHERE id=:id") suspend fun removeDraft(id: String)
    @Query("DELETE FROM pending_previews WHERE id=:id") suspend fun removePreview(id: String)
    @Query("DELETE FROM task_nodes WHERE id=:id") suspend fun removeNode(id: String)
    @Query("DELETE FROM task_occurrences WHERE nodeId=:id") suspend fun removeNodeOccurrences(id: String)
    @Query("DELETE FROM recurrence_templates WHERE nodeId=:id") suspend fun removeNodeTemplates(id: String)
    @Query("UPDATE task_occurrences SET hasHistory=1 WHERE id=:id") suspend fun markHistory(id: String)
    @Query("UPDATE outbox_commands SET state='RECONCILE' WHERE state IN ('SENDING','SENT','AWAITING_RESULT')") suspend fun reconcileInterruptedCommands()
}
