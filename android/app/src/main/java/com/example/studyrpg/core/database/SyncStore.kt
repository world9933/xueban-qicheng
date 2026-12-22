package com.example.studyrpg.core.database

import androidx.room.withTransaction
import com.example.studyrpg.core.model.WorldCommand
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** This store returns an ACK position only after Room has successfully committed the entire page. */
class SyncStore(private val db: StudyDatabase) {
    private val dao=db.dao()
    suspend fun initialize() = db.withTransaction { dao.reconcileInterruptedCommands(); controllerIdLocked() }
    suspend fun controllerId(): String = db.withTransaction { controllerIdLocked() }
    private suspend fun controllerIdLocked(): String = dao.meta("controllerId") ?: UUID.randomUUID().toString().also { dao.putMeta(MetadataEntity("controllerId",it)) }
    suspend fun binding(): DeviceBindingEntity? = dao.bindings().singleOrNull()
    suspend fun bind(binding: DeviceBindingEntity) = db.withTransaction {
        val existing=dao.bindings(); require(existing.isEmpty() || existing.all { it.stableDeviceId == binding.stableDeviceId && it.worldId == binding.worldId && it.worldEpoch == binding.worldEpoch }) { "此档案已绑定其他世界；首版不支持自动迁移权威设备" }
        require(binding.controllerId == controllerIdLocked()) { "控制档案身份不匹配" };dao.putBinding(binding)
    }
    /** Removes only the phone's association. World, tasks, ledgers and controller sequence survive. */
    suspend fun unbind(deviceId: String) = db.withTransaction {
        val bound = binding() ?: return@withTransaction
        require(bound.stableDeviceId == deviceId)
        require(dao.outbox().none { it.worldId == bound.worldId && it.worldEpoch == bound.worldEpoch &&
            it.state in setOf("QUEUED", "SENDING", "SENT", "AWAITING_RESULT", "RECONCILE", "RECONFIRM") }) { "请先核对所有待确认操作，再解除关联" }
        dao.removeBinding(deviceId)
    }
    suspend fun cursor(worldId: String, epoch: Long): SyncCursorEntity = dao.cursor(worldId,epoch) ?: SyncCursorEntity(worldId,epoch)
    suspend fun applyEvent(event: DeviceEventEntity, snapshot: WorldSnapshotEntity? = null,
        sessions: List<FocusSessionEntity> = emptyList(), segments: List<FocusSegmentEntity> = emptyList(),
        awards: List<CompletionAwardEntity> = emptyList()): SyncCursorEntity = applyPage(listOf(event),snapshot,sessions,segments,awards)

    suspend fun applyPage(events: List<DeviceEventEntity>, snapshot: WorldSnapshotEntity? = null,
        sessions: List<FocusSessionEntity> = emptyList(), segments: List<FocusSegmentEntity> = emptyList(),
        awards: List<CompletionAwardEntity> = emptyList()): SyncCursorEntity = db.withTransaction {
        require(events.isNotEmpty() || snapshot != null) { "事件页不可为空" }
        val worldId=events.firstOrNull()?.worldId ?: requireNotNull(snapshot).worldId
        val epoch=events.firstOrNull()?.worldEpoch ?: requireNotNull(snapshot).worldEpoch
        validateIdentity(worldId,epoch)
        require(events.all { it.worldId == worldId && it.worldEpoch == epoch && it.eventSeq>0 && it.worldRevision>=0 })
        require(snapshot == null || (snapshot.worldId == worldId && snapshot.worldEpoch == epoch))
        events.forEach { event ->
            val old=dao.event(event.eventId); val sequence=dao.eventAt(worldId,epoch,event.eventSeq)
            require(old == null || old == event) { "设备事件 ID 内容冲突" };require(sequence == null || sequence == event) { "设备事件序号内容冲突" }
            if(old == null) dao.insertEvent(event)
        }
        sessions.forEach { session ->
            require(session.worldId == worldId && session.worldEpoch == epoch && session.effectiveSeconds>=0)
            val old=dao.session(session.sessionId)
            require(old == null || (old.worldId == session.worldId && old.worldEpoch == session.worldEpoch))
            if(old == null || session.worldRevision>old.worldRevision) {
                require(old == null || session.effectiveSeconds>=old.effectiveSeconds) { "会话投入不可倒退" }
                dao.putSession(session); session.occurrenceId?.let { dao.markHistory(it) }
            } else if(session.worldRevision == old.worldRevision) require(session == old) { "同一会话版本内容冲突" }
        }
        segments.forEach { segment ->
            require(segment.effectiveSeconds>=0 && segment.sequence>=0); val session=requireNotNull(dao.session(segment.sessionId)) { "日片段缺少会话" }
            require(session.worldId == worldId && session.worldEpoch == epoch)
            val existing=dao.segment(segment.segmentId)
            require(existing == null || (existing.sessionId == segment.sessionId && existing.sequence == segment.sequence && existing.localDate == segment.localDate)) { "日片段身份冲突" }
            // An older checkpoint arriving late cannot reduce already-confirmed daily time.
            if(existing == null || segment.effectiveSeconds>existing.effectiveSeconds) dao.putSegment(segment)
        }
        awards.forEach { award ->
            val existing=dao.award(award.occurrenceId)
            require(existing == null || existing == award) { "同一实例重复奖励" }
            if(existing == null) dao.insertAward(award)
            dao.occurrence(award.occurrenceId)?.let { dao.putOccurrence(it.copy(rewardState="AWARDED")) }
        }
        if(snapshot != null) applySnapshotLocked(snapshot)
        val previous=cursor(worldId,epoch); var contiguous=previous.contiguousEventSeq
        while(dao.eventAt(worldId,epoch,Math.addExact(contiguous,1)) != null) contiguous++
        val durable=previous.copy(contiguousEventSeq=contiguous,snapshotRevision=dao.world(worldId,epoch)?.revision ?: previous.snapshotRevision)
        dao.putCursor(durable); durable
    }
    suspend fun applySnapshot(snapshot: WorldSnapshotEntity): Boolean = db.withTransaction {
        validateIdentity(snapshot.worldId,snapshot.worldEpoch); applySnapshotLocked(snapshot)
    }
    private suspend fun applySnapshotLocked(snapshot: WorldSnapshotEntity): Boolean {
        require(snapshot.revision>=0 && snapshot.lastEventSeq>=0 && snapshot.worldEpoch>=0)
        val old=dao.world(snapshot.worldId,snapshot.worldEpoch)
        if(old != null && snapshot.revision<old.revision) return false
        if(old != null && snapshot.revision == old.revision) { require(old == snapshot) { "同一世界版本内容冲突" };return false }
        dao.putWorld(snapshot)
        val cursor=cursor(snapshot.worldId,snapshot.worldEpoch)
        dao.putCursor(cursor.copy(snapshotRevision=snapshot.revision)) // Receiving a snapshot never acknowledges missing history.
        return true
    }
    /** Used only after the device explicitly reports its history has been compacted. */
    suspend fun recordHistoryGap(worldId: String, epoch: Long) = db.withTransaction { dao.putCursor(cursor(worldId,epoch).copy(historyIncomplete=true)) }
    private suspend fun validateIdentity(worldId: String, epoch: Long) {
        val bindings=dao.bindings();require(bindings.isEmpty() || bindings.any { it.worldId == worldId && it.worldEpoch == epoch }) { "设备世界身份不匹配" }
    }
}

class OutboxRepository(private val db: StudyDatabase) {
    private val dao=db.dao()
    val commands=dao.observeOutbox()
    val previews=dao.observePreviews()
    /** Allocate the wire identity and sequence and persist the exact canonical bytes in one transaction. */
    suspend fun enqueueWorldCommand(template: WorldCommand): OutboxCommandEntity = db.withTransaction {
        dao.command(template.commandId)?.let { existing ->
            val decoded=Json.decodeFromString<WorldCommand>(existing.payload)
            require(decoded == template.copy(commandSeq=decoded.commandSeq)) { "命令 ID 已被其他请求使用" }
            return@withTransaction existing
        }
        val key="commandSeq:${template.controllerId}";val persisted=dao.meta(key)?.toLong() ?: 0
        val next=Math.addExact(maxOf(persisted,dao.outbox().filter { it.controllerId == template.controllerId }.maxOfOrNull { it.commandSeq } ?: 0),1)
        val canonical=template.copy(commandSeq=next)
        enqueue(canonical.controllerId,canonical.worldId,canonical.worldEpoch,canonical.expectedRevision,Json.encodeToString(canonical),canonical.commandId)
    }
    suspend fun alignControllerHighWater(controllerId: String, highWater: Long) = db.withTransaction {
        require(highWater>=0);val key="commandSeq:$controllerId";val previous=dao.meta(key)?.toLong() ?: 0
        if(highWater>previous) dao.putMeta(MetadataEntity(key,highWater.toString()))
    }
    suspend fun enqueue(controllerId: String, worldId: String, epoch: Long, requestRevision: Long, payload: String,
        commandId: String = UUID.randomUUID().toString()): OutboxCommandEntity = db.withTransaction {
        require(controllerId.isNotBlank() && worldId.isNotBlank() && epoch>=0 && requestRevision>=0)
        dao.command(commandId)?.let { require(it.controllerId == controllerId && it.worldId == worldId && it.worldEpoch == epoch && it.payload == payload) { "命令 ID 已被其他请求使用" };return@withTransaction it }
        val key="commandSeq:$controllerId"; val persisted=dao.meta(key)?.toLong() ?: 0
        val next=Math.addExact(maxOf(persisted,dao.outbox().filter { it.controllerId == controllerId }.maxOfOrNull { it.commandSeq } ?: 0),1)
        val command=OutboxCommandEntity(commandId,controllerId,worldId,epoch,next,requestRevision,payload,createdAt=System.currentTimeMillis())
        dao.putMeta(MetadataEntity(key,next.toString()));dao.putCommand(command);command
    }
    suspend fun updateState(commandId: String, state: String, result: String? = null) = db.withTransaction {
        require(state in setOf("QUEUED","SENDING","SENT","AWAITING_RESULT","RECONCILE","CONFIRMED","REJECTED","RECONFIRM","RESULT_EXPIRED","BUSY_SESSION"))
        val old=requireNotNull(dao.command(commandId))
        if(old.state in setOf("CONFIRMED","REJECTED","RESULT_EXPIRED")) { require(state == old.state) { "终局命令不能重新执行" };return@withTransaction }
        require(old.state != "RECONFIRM" || state in setOf("RECONFIRM","CONFIRMED","REJECTED","RESULT_EXPIRED")) { "恢复命令需要重新与设备核验，不能自动重放" }
        dao.putCommand(old.copy(state=state,result=result ?: old.result))
    }
    suspend fun savePreview(preview: PendingPreviewEntity) = dao.putPreview(preview)
    suspend fun clearPreview(id: String) = dao.removePreview(id)
}
